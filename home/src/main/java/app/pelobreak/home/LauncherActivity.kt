package app.pelobreak.home

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.pelobreak.data.APPS
import app.pelobreak.data.RIDE_APP
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The bike's home screen: a clock, every app on the bike as a tile, and — when a newer
 * build of one of PeloBreak's apps exists — a card offering to install it right here.
 * Nothing to learn, no drawer to discover, and its own paper background so it can never
 * be mistaken for a black screen that has stopped working.
 */
class LauncherActivity : Activity() {

    private lateinit var grid: GridView
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var count: TextView
    private lateinit var updateCard: LinearLayout
    private lateinit var updateTitle: TextView
    private lateinit var updateBody: TextView
    private lateinit var updateInstall: TextView
    private lateinit var updateLater: TextView

    private var apps: List<ResolveInfo> = emptyList()

    private val watch by lazy { UpdateWatch(this) }
    private var pending: List<AppUpdate> = emptyList()
    private var checking = false
    private var installing = false
    private var message: String? = null

    private val ticker = Handler(Looper.getMainLooper())
    private val everyMinute = object : Runnable {
        override fun run() {
            showTime()
            ticker.postDelayed(this, 20_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Before Compose-free drawing starts, the window itself is paper rather than the
        // default black, so there is not one black frame on the way in.
        window.setBackgroundDrawableResource(R.color.paper)
        setContentView(buildLayout())
        showTime()
    }

    override fun onResume() {
        super.onResume()
        loadApps()
        showTime()
        // Android can answer an install after this screen is back in front, so the card
        // listens as well as looking when it resumes.
        UpdateStatus.onAnswered = { afterInstall() }
        // A restart inside the twelve-hour window should show what was already found.
        if (pending.isEmpty()) pending = watch.remembered()
        afterInstall()
        startCheck()
        ticker.removeCallbacks(everyMinute)
        ticker.post(everyMinute)
    }

    override fun onPause() {
        UpdateStatus.onAnswered = null
        ticker.removeCallbacks(everyMinute)
        super.onPause()
    }

    /** There is nowhere to go back to from Home, so nothing happens. */
    @Deprecated("Home has no back stack")
    override fun onBackPressed() = Unit

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.paper))
            setPadding(dp(40), dp(30), dp(40), dp(20))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        val times = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        clock = TextView(this).apply {
            setTextColor(getColor(R.color.ink))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 46f)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        date = TextView(this).apply {
            setTextColor(getColor(R.color.ink_soft))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }
        times.addView(clock)
        times.addView(date)
        header.addView(
            times,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        count = TextView(this).apply {
            setTextColor(getColor(R.color.ink_soft))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.END
        }
        header.addView(count)
        root.addView(header)

        // Between the clock and the apps: what the bike wants to say, before what it holds.
        root.addView(
            buildUpdateCard(),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(22) }
        )

        grid = GridView(this).apply {
            numColumns = 3
            horizontalSpacing = dp(16)
            verticalSpacing = dp(16)
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, dp(26), 0, 0)
            adapter = AppsAdapter()
        }
        grid.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
            apps.getOrNull(position)?.let(::open)
        }
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        return root
    }

    private fun buildUpdateCard(): View {
        updateCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card)
            setPadding(dp(22), dp(18), dp(22), dp(12))
            visibility = View.GONE
        }
        updateTitle = TextView(this).apply {
            setTextColor(getColor(R.color.ink))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        }
        updateBody = TextView(this).apply {
            setTextColor(getColor(R.color.ink_soft))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(6), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(10), 0, 0)
        }
        updateLater = action("Not now") { later() }
        updateInstall = action("Install") { installFirst() }.apply {
            setTextColor(getColor(R.color.accent))
            typeface = Typeface.DEFAULT_BOLD
        }
        actions.addView(updateLater)
        actions.addView(updateInstall)

        updateCard.addView(updateTitle)
        updateCard.addView(updateBody)
        updateCard.addView(actions)
        return updateCard
    }

    private fun action(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(getColor(R.color.ink))
        setPadding(dp(16), dp(8), dp(2), dp(8))
        isClickable = true
        setOnClickListener { onClick() }
    }

    /**
     * Looks for a newer build of the apps on this bike, at most once every twelve hours,
     * and so at boot. A bike that could not reach anyone at all tries again in ten minutes
     * rather than leaving the rider without a card until tomorrow.
     */
    private fun startCheck() {
        if (checking || installing || !watch.due()) return
        checking = true
        watch.check { found, reached ->
            checking = false
            if (installing) return@check
            pending = found
            render()
            if (!reached) ticker.postDelayed({ startCheck() }, 10 * 60 * 1000)
        }
    }

    /** Reads the result of an install that finished while the installer was on top. */
    private fun afterInstall() {
        if (UpdateStatus.finished) {
            UpdateStatus.finished = false
            installing = false
            pending = pending.filterNot(watch::isCurrent)
            // The tile was last drawn while Android was still swapping the package in,
            // when its label and icon may not have been readable yet.
            loadApps()
        }
        UpdateStatus.message?.let { text ->
            UpdateStatus.message = null
            message = text
        }
        render()
    }

    private fun render() {
        if (installing) {
            // The card is already saying what it is doing; leave its words alone.
            updateCard.visibility = View.VISIBLE
            updateInstall.visibility = View.GONE
            updateLater.visibility = View.GONE
            return
        }

        val problem = message
        if (problem != null) {
            updateTitle.text = "Not installed"
            updateBody.text = problem
            updateInstall.visibility = View.GONE
            updateLater.text = "Dismiss"
            updateLater.visibility = View.VISIBLE
            updateCard.visibility = View.VISIBLE
            return
        }

        val next = pending.firstOrNull()
        if (next == null) {
            updateCard.visibility = View.GONE
            return
        }

        updateTitle.text = if (pending.size == 1) {
            "${next.app.name} ${next.shown} is ready"
        } else {
            "${pending.size} updates are ready"
        }
        updateBody.text = if (pending.size == 1) {
            "A newer build than the one on this bike. Install it here and Android will ask you to confirm."
        } else {
            pending.joinToString(" · ") { "${it.app.name} ${it.shown}" }
        }
        updateInstall.text = "Install ${next.app.name}"
        updateInstall.visibility = View.VISIBLE
        updateLater.text = "Not now"
        updateLater.visibility = View.VISIBLE
        updateCard.visibility = View.VISIBLE
    }

    private fun installFirst() {
        val next = pending.firstOrNull() ?: return
        if (installing) return
        installing = true
        message = null
        updateTitle.text = next.app.name
        updateBody.text = "Downloading…"
        render()
        watch.install(
            next,
            onStage = { stage -> if (installing) updateBody.text = stage },
            onFailed = { reason ->
                installing = false
                message = reason
                render()
            }
        )
    }

    private fun later() {
        val problem = message
        if (problem != null) {
            message = null
            render()
            return
        }
        val next = pending.firstOrNull() ?: return
        // Not now means not this build: the card returns for something newer.
        watch.snooze(next)
        pending = pending.drop(1)
        render()
    }

    private fun showTime() {
        val now = Date()
        clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        date.text = SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(now)
    }

    private fun loadApps() {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val found = runCatching {
            packageManager.queryIntentActivities(launcher, 0)
        }.getOrDefault(emptyList())
            .filter { info ->
                val id = info.activityInfo?.packageName ?: return@filter false
                id != packageName && id != "app.pelobreak"
            }

        apps = found.sortedWith(
            compareBy(
                { info -> PREFERRED.indexOf(info.activityInfo.packageName).let { if (it < 0) PREFERRED.size else it } },
                { info -> labelFor(info).lowercase(Locale.getDefault()) }
            )
        )
        (grid.adapter as? AppsAdapter)?.notifyDataSetChanged()
        count.text = when (apps.size) {
            0 -> "No apps yet"
            1 -> "1 app"
            else -> "${apps.size} apps"
        }
    }

    private fun open(info: ResolveInfo) {
        val activity = info.activityInfo ?: return
        val component = ComponentName(activity.packageName, activity.name)
        val launch = packageManager.getLaunchIntentForPackage(activity.packageName)
            ?: Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(component)
        launch.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )
        runCatching { startActivity(launch) }
    }

    private inner class AppsAdapter : BaseAdapter() {
        override fun getCount(): Int = apps.size
        override fun getItem(position: Int): Any? = apps.getOrNull(position)
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tile = (convertView as? LinearLayout) ?: LinearLayout(this@LauncherActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.tile)
                setPadding(dp(8), dp(16), dp(8), dp(14))
            }

            val icon: ImageView
            val label: TextView
            if (tile.childCount == 0) {
                icon = ImageView(this@LauncherActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(54), dp(54))
                }
                label = TextView(this@LauncherActivity).apply {
                    setTextColor(getColor(R.color.ink))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(9), 0, 0)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                tile.addView(icon)
                tile.addView(label)
            } else {
                icon = tile.getChildAt(0) as ImageView
                label = tile.getChildAt(1) as TextView
            }

            val info = apps.getOrNull(position)
            icon.setImageDrawable(
                info?.let { runCatching { it.loadIcon(packageManager) }.getOrNull() }
            )
            label.text = info?.let(::labelFor).orEmpty()
            return tile
        }
    }

    /**
     * What to call an app on its tile. When an activity carries no label of its own, Android
     * falls back to the class name — Grupetto 0.0.64 arrived that way, and a tile reading
     * "com.spop.poverlay.MainActivity" after an update is not a name a rider recognises — so
     * a name that looks like a class is replaced by the app's own label. While Android is
     * swapping a package in, even that label can be missing (DuckDuckGo's tile read
     * "com.duckduckgo.app.launch.Launcher" just after an update), so the catalogue's name for
     * a known app is the last fallback.
     */
    private fun labelFor(info: ResolveInfo): String {
        val activity = runCatching { info.loadLabel(packageManager) }.getOrNull()?.toString().orEmpty()
        if (isHumanName(activity)) return activity
        val application = info.activityInfo?.applicationInfo
        val app = application
            ?.let { runCatching { packageManager.getApplicationLabel(it) }.getOrNull() }
            ?.toString()
        if (isHumanName(app)) return app!!
        val known = info.activityInfo?.packageName?.let { id ->
            (APPS + RIDE_APP).firstOrNull { it.packageId == id }?.name
        }
        return known ?: activity
    }

    private fun isHumanName(text: String?): Boolean = !text.isNullOrBlank() && !text.contains('.')

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private companion object {
        /**
         * The order a rider reaches for these in. Everything else follows alphabetically,
         * because a bike with eight apps should not need a second page.
         */
        val PREFERRED = listOf(
            "app.pelobreak.ride",
            "dev.digitalducktape.openride.real",
            "com.spop.poverlay",
            "dev.lelonio.square",
            "org.schabi.newpipe",
            "com.duckduckgo.mobile.android",
            "org.fdroid.fdroid",
            "com.aurora.store"
        )
    }
}
