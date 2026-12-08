package app.pelobreak.data

/**
 * PeloBreak Ride: the class app for the bike's own screen. A second APK carried inside this
 * one, like the home screen, and installed over adb. It is not offered to the phone app
 * because every screen in it is meant for the bike's big screen and sensor service.
 */
object RideApp {
    const val PACKAGE = "app.pelobreak.ride"
    const val LABEL = "PeloBreak Ride"
    const val ASSET = "pelobreak-ride.apk"
}
