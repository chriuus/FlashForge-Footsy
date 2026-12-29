package org.footsy.app

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import org.footsy.app.PrinterStatus.State
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Something about a print that is worth a sound. */
internal data class PrintNews(val title: String, val text: String, val runout: Runout? = null) {
    companion object {
        /** What happened since the last look at the print [file], which was [before]. Null when there is nothing to tell. [knew] means that a runout is no news. */
        fun between(before: State, now: PrinterStatus, file: String, knew: Boolean = false): PrintNews? {
            val name = JobName.title(file)
            val why = now.message.trim().lineSequence().firstOrNull().orEmpty().take(160)
            return when {
                // Another print has begun, so nobody waits for news about this one.
                now.file.isNotEmpty() && now.file != file && now.state != State.NOT_READY -> null
                now.state == State.FINISHED -> PrintNews("Your print is done", "$name is finished. Clear the bed before the next print.")
                now.state == State.CANCELED -> PrintNews("Print canceled", "$name was stopped before it was done.")
                now.state == State.FAILED || now.state == State.NOT_READY -> PrintNews("Your print stopped with a problem", why.ifEmpty { "Look at the printer’s screen." })
                // The printer was restarted or cleared before the next look. How the print went is not known.
                now.state == State.IDLE -> PrintNews("Your print has ended", "$name is no longer printing. Look at the printer.")
                now.runout != null -> if (knew) null else PrintNews("Tool ${now.runout.head} ran out of filament", "$name waits for you. Put in new filament and load it, or continue with another tool.", now.runout)
                now.state == State.PAUSED && before == State.PRINTING -> PrintNews("Your print is paused", why.ifEmpty { "$name waits for you. Look at the printer." })
                else -> null
            }
        }
    }
}

/**
 * Follows one print after Footsy was left, shows how far it is and tells when it ends or pauses. It only reads the
 * status, about once a minute, and ends with the print. The user has to turn this on.
 */
class PrintAlerts : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val mine by lazy { MyPrinter(this) }
    private val notices by lazy { getSystemService(NotificationManager::class.java) }
    private val alarms by lazy { getSystemService(AlarmManager::class.java) }
    private val awake by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "footsy:print").apply { setReferenceCounted(false) } }
    private var address: String? = null
    private var file: String? = null
    private var state = State.PRINTING
    /** How long the print had run when its filament ran out. It stands still during a pause, so another number means another runout. */
    private var empty: Double? = null
    private var about: PrintFile? = null
    private var picture: Bitmap? = null
    private var looking = false
    private var since = 0L
    private var answered = 0L
    private var over = false
    private var doubts = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        channels(notices)
        since = SystemClock.elapsedRealtime()
        answered = since
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val shown = runCatching {
            val first = progress("Following your print", "Looking at the printer", null)
            if (Build.VERSION.SDK_INT >= 29) startForeground(PROGRESS, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(PROGRESS, first)
        }.isSuccess
        // Android ended this process and started it again. The print goes on, or it is over and the user wants to know.
        if (file == null && intent?.action == null) file = mine.following
        if (!shown || intent?.action == STOP) declined = file ?: ""
        if (!shown || intent?.action == STOP || mine.alerts != true || mine.address == null) { end(); return START_NOT_STICKY }
        look()
        return START_STICKY
    }

    private fun look() {
        if (looking || over) return
        val where = mine.address
        if (mine.alerts != true || where == null || address != null && address != where) return end()
        address = where
        looking = true
        // Long enough for one answer. Android may put the phone to sleep again afterwards.
        awake.acquire(30_000)
        val known = file
        thread(name = "print-alerts") {
            val result = runCatching {
                val link = PrinterLink(where)
                val now = link.status()
                val about = if (now.active && (now.file != known || this.about == null)) runCatching { link.about(now.file) }.getOrNull() else null
                Triple(now, about, about?.picture?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() })
            }
            main.post {
                looking = false
                if (over) return@post
                result.onSuccess { (now, about, image) -> read(now, about, image) }.onFailure { lost() }
            }
        }
    }

    private fun read(now: PrinterStatus, news: PrintFile?, image: Bitmap?) {
        answered = SystemClock.elapsedRealtime()
        val old = file
        // While Klipper reconnects it is not ready for a moment, so look twice before raising an alarm.
        if (now.state == State.NOT_READY && old != null && ++doubts < 3) return next(QUICK / 2, true)
        doubts = 0
        if (old != null) PrintNews.between(state, now, old, empty.let { it != null && now.elapsed - it < 2 })?.let(::tell)
        empty = now.elapsed.takeIf { now.runout != null }
        if (!now.active) {
            // Right after a start the printer may not say yet that it prints.
            if (old == null && answered - since < PATIENCE) return next(QUICK)
            return end()
        }
        if (news != null && now.file == old) { about = news; picture = image }
        if (now.file != old) { file = now.file; mine.following = file; about = news; picture = image }
        if (now.state == State.PRINTING) notices.cancel(NEWS)
        state = now.state
        val left = now.left(about?.estimate)
        val percent = (now.progress * 100).roundToInt()
        // Android hides the second line behind the bar until the notification is opened, so the time comes first.
        val title = listOfNotNull(if (now.runout != null) "Out of filament" else if (now.state == State.PAUSED) "Paused" else left?.let { "${duration(it)} left" }, JobName.title(now.file)).joinToString("  ·  ")
        notices.notify(PROGRESS, progress(title, "$percent% done", percent))
        // The end is near, so stay awake for it. Before that a phone that lies still only wakes up now and then.
        val near = now.state == State.PRINTING && left != null && left < NEAR
        next(if (near) QUICK else PAUSE, near)
    }

    /** Out of the house or the printer is off. Keep trying for a while, less often. */
    private fun lost() {
        val gone = SystemClock.elapsedRealtime() - answered
        if (gone > GIVE_UP || file == null && gone > PATIENCE) return end()
        if (gone > PAUSE * 3) file?.let { notices.notify(PROGRESS, progress(JobName.title(it), "Can’t reach your printer. Still trying.", null)) }
        next(if (gone > PAUSE * 3) PAUSE * 5 else PAUSE)
    }

    private fun next(after: Long, stay: Boolean = false) {
        if (stay) awake.acquire(after + 30_000) else awake.release()
        main.removeCallbacks(again)
        main.postDelayed(again, after)
        // The handler stands still while the phone sleeps. The alarm wakes it, about every ten minutes at worst.
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + after + 15_000, wake())
    }
    private val again = Runnable { look() }
    private fun wake() = PendingIntent.getForegroundService(this, 1, Intent(this, PrintAlerts::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun end() {
        over = true
        mine.following = null
        main.removeCallbacksAndMessages(null)
        alarms.cancel(wake())
        if (awake.isHeld) awake.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        over = true
        running = false
        main.removeCallbacksAndMessages(null)
        if (awake.isHeld) awake.release()
        super.onDestroy()
    }

    private fun tell(news: PrintNews) {
        // Whoever looks at Footsy sees it there.
        if (visible?.invoke() == true) return
        notices.notify(NEWS, Notification.Builder(this, ALERTS).setSmallIcon(R.drawable.ic_printer).setContentTitle(news.title).setContentText(news.text)
            .setStyle(Notification.BigTextStyle().bigText(news.text)).setLargeIcon(picture).setContentIntent(open()).setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS).setColor(PINK).apply {
                // These only open the question in Footsy. Nothing reaches the printer from here, not even by a tap in the pocket.
                if (news.runout != null) for ((i, name) in listOf("Load", "Switch tool").withIndex())
                    addAction(Notification.Action.Builder(null, name, open(i + 1)).build())
            }.build())
    }

    private fun progress(title: String, text: String, percent: Int?) = Notification.Builder(this, FOLLOW).setSmallIcon(R.drawable.ic_printer)
        .setContentTitle(title).setContentText(text).setLargeIcon(picture).setContentIntent(open()).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
        .setCategory(Notification.CATEGORY_PROGRESS).setColor(PINK)
        .addAction(Notification.Action.Builder(null, "Stop following", PendingIntent.getService(this, 2, Intent(this, PrintAlerts::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)).build())
        .apply {
            if (percent != null) setProgress(100, percent, false)
            if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }.build()

    /** [ask] is what to ask about a runout right away: 1 to load, 2 to switch. */
    private fun open(ask: Int = 0) = PendingIntent.getActivity(this, 3 + ask, Intent(this, MainActivity::class.java).setAction(SHOW_DEVICE).putExtra(ASK, ask), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    companion object {
        private const val PINK = 0xFFC2005D.toInt()
        const val ASK = "ask"
        const val SHOW_DEVICE = "org.footsy.app.DEVICE"
        internal const val PROGRESS = 1
        internal const val NEWS = 2
        private const val STOP = "stop"
        private const val BEGIN = "begin"
        private const val FOLLOW = "progress"
        private const val ALERTS = "alerts"
        /** Milliseconds between two looks. Tests are less patient. */
        internal var PAUSE = 60_000L
        internal var QUICK = 20_000L
        private const val PATIENCE = 5 * 60_000L
        private const val GIVE_UP = 6 * 3600_000L
        /** Seconds before the expected end. */
        private const val NEAR = 600.0
        /** Set while Footsy is on the screen. True when that shows the printer. Main thread only, like [running]. */
        internal var visible: (() -> Boolean)? = null
        internal var running = false
            private set
        /** The print that the user does not want to follow. */
        private var declined: String? = null

        /** Only works while Footsy is on the screen. Android does not let an app begin this from the background. */
        @SuppressLint("ObsoleteSdkInt")
        internal fun follow(context: Context, mine: MyPrinter, file: String?) {
            if (running || file != null && file == declined || mine.alerts != true || mine.address == null || !allowed(context)) return
            running = runCatching { context.startForegroundService(Intent(context, PrintAlerts::class.java).setAction(BEGIN)) }.isSuccess
        }
        internal fun stop(context: Context) {
            context.stopService(Intent(context, PrintAlerts::class.java))
            running = false
        }
        /** The user looks at the printer, so the last news is old. */
        internal fun seen(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(NEWS)
        internal fun allowed(context: Context) = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        private fun channels(notices: NotificationManager) {
            notices.createNotificationChannel(NotificationChannel(FOLLOW, "Print progress", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            notices.createNotificationChannel(NotificationChannel(ALERTS, "Print done, paused or stopped", NotificationManager.IMPORTANCE_HIGH))
        }
    }
}
