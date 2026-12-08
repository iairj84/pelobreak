package com.jackwallner.pelojack.bike

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private const val TAG = "PelojackBike"

// The original Bike (Gen 2, RB1VQ) publishes its sensors through IV1Interface: bind it,
// register a callback, and the service pushes a BikeData frame about once a second. The
// Bike+ interface that BikePlus.kt binds answers with a null binder on this tablet, which is
// why the screen said "Bike service returned no binder".
private const val V1_INTERFACE = "com.onepeloton.affernetservice.IV1Interface"
private const val V1_CALLBACK = "com.onepeloton.affernetservice.IV1Callback"

// IV1Interface transaction codes. OpenRide reconstructed them from the tablet's own service and
// grupetto has run the same path on this bike; AIDL numbers methods 1..N in declaration order.
private const val TRANSACTION_REGISTER_CALLBACK = 1
private const val TRANSACTION_UNREGISTER_CALLBACK = 2
private const val TRANSACTION_SET_REPORT_RATE = 4

// IV1Callback codes. The service calls these one way, so there is no reply parcel.
private const val CALLBACK_DATA = 1
private const val CALLBACK_ERROR = 2

private const val REPORT_RATE_MS = 200
private const val BIND_ATTEMPTS = 24
private const val BIND_RETRY_MS = 5_000L
private const val CLIENT_ID = "PeloBreak Ride"

/**
 * The original Bike's sensors, read through Peloton's own affernet system service.
 *
 * The service is exported and unguarded, so a sideloaded app may bind it. It then pushes a
 * BikeData frame: cadence in rpm, power in hundredths of a watt, and the resistance the knob is
 * at. Speed is not in the frame; the stock app works it out from power, and so does [PowerCurve]
 * where a speed is needed.
 *
 * The protocol is not Jack's: it comes from OpenRide (MIT, digitalducktape) and grupetto
 * (doudar), both of which documented the interface on this exact tablet. The frame layout is
 * read in the order their captures show, and only the six fields this app uses are read.
 */
class AffernetBike(
    private val context: Context,
    private val scope: CoroutineScope,
) : Bike {
    override val label = "Bike"
    override val telemetry = MutableStateFlow(Telemetry())
    override val link = MutableStateFlow(BikeLink.Connecting)
    override val lastError = MutableStateFlow<String?>(null)

    // The original Bike's resistance is the knob. There is no motor, and the sensor service
    // has no call for one, so every screen hides its resistance buttons when this is false.
    override val hasResistanceMotor = false

    /** The last frame as the service sent it, for the Bike screen. */
    val raw = MutableStateFlow<String?>(null)

    private val resistanceFilter = SpikeFilter()

    @Volatile
    private var binder: IBinder? = null

    /** What the service calls for every frame. Runs on a binder thread, so it only publishes. */
    private val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = when (code) {
            CALLBACK_DATA -> {
                data.enforceInterface(V1_CALLBACK)
                // AIDL sends a nullable parcelable as [int hasData][BikeData if hasData != 0].
                if (data.readInt() != 0) frame(data)
                true
            }
            CALLBACK_ERROR -> {
                data.enforceInterface(V1_CALLBACK)
                sensorError(data.readLong())
                true
            }
            else -> super.onTransact(code, data, reply, flags)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null) {
                fail("Bike service returned no binder")
                return
            }
            binder = service
            register(service)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binder = null
            link.value = BikeLink.Connecting
        }

        override fun onNullBinding(name: ComponentName?) {
            binder = null
            fail("Bike service refused its sensor interface")
        }

        // The service process was replaced (e.g. a Peloton update): bind again from scratch.
        override fun onBindingDied(name: ComponentName?) {
            binder = null
            link.value = BikeLink.Connecting
            lastError.value = "Bike service binding died, reconnecting"
            runCatching { context.unbindService(this) }
            scope.launch {
                delay(BIND_RETRY_MS)
                bind()
            }
        }
    }

    override fun start() {
        scope.launch { bind() }
    }

    // Right after the tablet boots into the app the bike service may not be ready, so binding is
    // retried for a while before the bike is reported unavailable for good.
    private suspend fun bind() {
        val intent = Intent(V1_INTERFACE).setPackage(BIKE_SERVICE_PACKAGE)
        repeat(BIND_ATTEMPTS) {
            val bound = try {
                context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            } catch (e: SecurityException) {
                fail("Not allowed to bind: ${e.message}")
                return
            }
            if (bound) return
            runCatching { context.unbindService(connection) }
            lastError.value = "Bike service not found, retrying"
            delay(BIND_RETRY_MS)
        }
        fail("Bike service not found")
    }

    /**
     * Subscribes to frames. Registration is two-way: the service answers with an exception
     * marker, so the reply parcel is read even though nothing else comes back.
     */
    private fun register(service: IBinder) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(V1_INTERFACE)
            data.writeStrongBinder(callback)
            data.writeString(CLIENT_ID)
            check(service.transact(TRANSACTION_REGISTER_CALLBACK, data, reply, 0)) { "registration not accepted" }
            reply.readException()
            askForFastFrames(service)
        } catch (e: Exception) {
            fail("Sensor registration failed: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** Best effort: some firmware streams at its own rate whatever is asked. */
    private fun askForFastFrames(service: IBinder) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(V1_INTERFACE)
            data.writeInt(REPORT_RATE_MS)
            if (!service.transact(TRANSACTION_SET_REPORT_RATE, data, reply, 0)) return
            reply.readException()
            reply.readInt()
        } catch (e: Exception) {
            Log.d(TAG, "Report rate refused: ${e.message}")
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /**
     * BikeData starts with rpm, power in hundredths of a watt, stepper position, load cell
     * reading, current resistance and target resistance. Everything after that is calibration
     * and error data this app does not use, so it is left unread.
     */
    private fun frame(data: Parcel) {
        val rpm = data.readLong()
        val centiwatts = data.readLong()
        data.readLong()
        data.readLong()
        val current = data.readInt()
        val target = data.readInt()
        val watts = (centiwatts / 100).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        val text = "rpm $rpm, power $centiwatts cW, resistance $current, target $target"
        if (text != raw.value) {
            Log.d(TAG, text)
            raw.value = text
        }
        telemetry.value = Telemetry(
            cadenceRpm = rpm.coerceIn(0, 250).toInt(),
            powerWatts = watts,
            resistance = resistanceFilter.add(current).coerceIn(MIN_RESISTANCE, MAX_RESISTANCE),
        )
        if (link.value != BikeLink.Live) {
            link.value = BikeLink.Live
            lastError.value = null
        }
    }

    private fun sensorError(code: Long) {
        lastError.value = "Bike reported a sensor error ($code)"
        link.value = BikeLink.Unavailable
    }

    override fun setResistance(target: Int) {
        // The original Bike's resistance is the knob. There is no motor to move it, and the
        // service has no call for it, so say that rather than pretend the button did something.
        lastError.value = "Resistance on this bike is the knob; the app can only read it."
    }

    private fun fail(message: String) {
        lastError.value = message
        link.value = BikeLink.Unavailable
    }
}
