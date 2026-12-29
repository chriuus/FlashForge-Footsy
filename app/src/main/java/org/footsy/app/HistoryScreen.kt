package org.footsy.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.File
import kotlin.concurrent.thread

/** The printer's own history. A file that Footsy sliced can be printed again, after the same checks as a new one. */
@SuppressLint("ViewConstructor")
internal class HistoryScreen(private val host: MainActivity, private val address: String) : LinearLayout(host) {
    private val ui = host.ui
    private val look = ui.look
    private val list = ui.column().apply { setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(24)) }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var gone = false
    @Volatile private var videos = emptyMap<PastPrint, Video>()

    init {
        orientation = VERTICAL
        setBackgroundColor(look.ground)
        add(ui.row().apply {
            setPadding(ui.dp(8), ui.dp(8), ui.dp(16), ui.dp(8))
            addView(ui.round(R.drawable.ic_back, "Back", under = look.ground) { host.goHome() }, ui.dp(48), ui.dp(48))
            fill(ui.text("Print history", 22, look.ink, 800).apply { isAccessibilityHeading = true }, 4)
        })
        addView(ScrollView(host).apply {
            addView(FrameLayout(host).apply { at(list, Gravity.CENTER_HORIZONTAL, minOf(resources.displayMetrics.widthPixels, ui.dp(600))) })
        }, LayoutParams(-1, 0, 1f))
        setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            i
        }
        load()
    }

    override fun onDetachedFromWindow() { gone = true; super.onDetachedFromWindow() }

    private fun load() {
        list.removeAllViews()
        list.add(ui.busy("Reading the history"), 24)
        SliceJobs.withPrinter(address, { link -> link.history()?.also { videos = Video.of(it, runCatching { link.videos() }.getOrDefault(emptyList())) } }) { result ->
            if (gone) return@withPrinter
            list.removeAllViews()
            result.onSuccess { prints ->
                if (prints.isNullOrEmpty()) list.add(ui.text(if (prints == null) "Your printer doesn’t keep a history." else "No prints yet.", 16, look.soft), 24)
                else show(prints)
            }.onFailure {
                list.add(ui.text((it as? PrinterProblem)?.message ?: "Couldn’t read the history.", 16, look.soft), 24)
                list.add(ui.button("Try again", icon = R.drawable.ic_refresh) { load() }, 16)
            }
        }
    }

    private fun show(prints: List<PastPrint>) {
        val views = prints.map { print -> ImageView(host).also { view ->
            view.background = ui.shape(look.well, 14)
            view.setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5))
            picture(view, pictures[key(print)])
            list.add(line(print, view), 10)
        } }
        // One after the other, because the printer has more important things to do.
        thread(name = "history-pictures") {
            val link = runCatching { PrinterLink(address) }.getOrNull() ?: return@thread
            for ((print, view) in prints.zip(views)) {
                if (gone) break
                if (print.sent == null || print.picture == null || pictures[key(print)] != null) continue
                val image = link.picture(print.file, print.picture)?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() } ?: continue
                pictures.put(key(print), image)
                main.post { if (!gone) picture(view, image) }
            }
        }
    }

    private fun key(print: PastPrint) = "$address ${print.file} ${print.sent?.modified}"

    private fun picture(view: ImageView, image: Bitmap?) {
        view.imageTintList = if (image == null) android.content.res.ColorStateList.valueOf(look.soft) else null
        view.scaleType = if (image == null) ImageView.ScaleType.CENTER else ImageView.ScaleType.FIT_CENTER
        if (image == null) view.setImageResource(R.drawable.ic_cube) else view.setImageBitmap(image)
    }

    private fun day(print: PastPrint): CharSequence = DateUtils.formatDateTime(host, (print.start * 1000).toLong(),
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME)

    private fun ink(print: PastPrint) = when (print.result) {
        PastPrint.Result.FINISHED -> look.good
        PastPrint.Result.RUNNING -> look.accent
        PastPrint.Result.CANCELED -> look.soft
        PastPrint.Result.FAILED -> look.warn
    }
    private fun took(print: PastPrint) = print.seconds.takeIf { it > 0 }?.let { (if (print.result == PastPrint.Result.FINISHED) "in " else "after ") + duration(it) }

    private fun line(print: PastPrint, view: ImageView) = ui.row().apply {
        background = ui.touch(ui.shape(look.surface, 20), 20)
        setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
        addView(view, ui.dp(68), ui.dp(68))
        fill(ui.column().apply {
            addView(ui.text(JobName.title(print.file), 16, look.ink, 600).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            addView(ui.text(listOfNotNull(print.result.text, took(print)).joinToString(" "), 14, ink(print), 500))
            addView(ui.text(listOfNotNull(day(print), if (print in videos) "Timelapse" else null).joinToString("  ·  "), 13, look.soft))
        }, 12)
        if (print.refusal == null) addView(ui.round(R.drawable.ic_refresh, "Print ${JobName.title(print.file)} again", under = look.well) { again(print) },
            LayoutParams(ui.dp(46), ui.dp(46)).apply { marginStart = ui.dp(8) })
        contentDescription = listOfNotNull(JobName.title(print.file), listOfNotNull(print.result.text, took(print)).joinToString(" "), day(print), if (print in videos) "Timelapse" else null).joinToString(". ")
        setOnClickListener { details(print) }
    }

    /** The model of this print, while this phone still has it. */
    private fun model(print: PastPrint) = host.mine.record(print.file)?.model?.let(host.recents::find)

    private fun details(print: PastPrint) = ui.sheet(JobName.title(print.file)) { close ->
        add(ui.row().apply {
            pictures[key(print)]?.let { addView(ImageView(host).apply {
                setImageBitmap(it)
                background = ui.shape(look.well, 20)
                setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
                contentDescription = "Picture of the print"
            }, LayoutParams(ui.dp(120), ui.dp(120)).apply { marginEnd = ui.dp(16) }) }
            fill(ui.column().apply {
                addView(ui.text(listOfNotNull(print.result.text, took(print)).joinToString(" "), 17, ink(print), 700))
                addView(ui.text(day(print), 14, look.soft))
                print.grams?.let { addView(ui.text("%.1f g for the whole print".format(it), 14, look.soft)) }
            })
        })
        if (print.colors.isNotEmpty() || print.material.isNotEmpty()) add(ui.row().apply {
            print.colors.take(4).forEachIndexed { i, hex -> addView(ui.dot(hex), LayoutParams(ui.dp(28), ui.dp(28)).apply { if (i > 0) marginStart = ui.dp(6) }) }
            fill(ui.text(print.material, 15, look.soft), 12)
        }, 16)
        print.refusal.let { why ->
            if (why == null) add(ui.button("Print again", Ui.Kind.MAIN, R.drawable.ic_refresh) { close(); again(print) }, 18)
            else add(ui.text(why, 15, look.soft), 16)
        }
        val video = videos[print]
        if (video != null) add(ui.button("Watch the timelapse", icon = R.drawable.ic_play) { close(); watch(video) }, 10)
        else if (print.result == PastPrint.Result.FINISHED && host.mine.record(print.file)?.made?.timelapse == true)
            add(ui.text("There is no timelapse yet. The printer makes the video after the print, which can take a few minutes.", 14, look.soft), 12)
        model(print)?.let { item -> add(ui.button("Open the model", icon = R.drawable.ic_cube) { close(); host.open(item) }, 10) }
    }

    // ---- Timelapse ----

    /** Loads the whole video first. The printer is slow, and a video that stops all the time is no fun. */
    private fun watch(video: Video) {
        val file = File.createTempFile("timelapse-", ".mp4", host.cacheDir)
        var stopped = false
        val bar = ui.bar()
        val wait = ui.sheet("Loading the timelapse", closable = false) { close ->
            add(bar, 0, ui.dp(10))
            add(ui.button("Cancel") { stopped = true; close() }, 14)
        }
        SliceJobs.withPrinter(address, { link ->
            if (file.usableSpace < video.size + (100L shl 20)) throw PrinterProblem("There is not enough free storage on this phone for the video.")
            link.fetch(video, file, { stopped || gone }) { main.post { bar.progress = it } }
        }) { result ->
            wait.dismiss()
            if (gone || stopped) { file.delete(); return@withPrinter }
            result.onSuccess { play(video, file) }.onFailure {
                file.delete()
                ui.tell("Couldn’t load the timelapse", (it as? PrinterProblem)?.message ?: "Try again.")
            }
        }
    }

    private fun play(video: Video, file: File) {
        val view = object : android.widget.VideoView(host) {
            var shape = 9f / 16
            /** As wide as the sheet, but never taller than half the screen. */
            override fun onMeasure(w: Int, h: Int) {
                val most = resources.displayMetrics.heightPixels / 2
                val wide = MeasureSpec.getSize(w)
                val high = (wide * shape).toInt()
                if (high <= most) setMeasuredDimension(wide, high) else setMeasuredDimension((most / shape).toInt(), most)
            }
        }
        ui.sheet("Timelapse") {
            add(FrameLayout(host).apply { addView(view, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) }, 4)
            view.contentDescription = "Timelapse of your print. Tap to pause or play."
            view.setOnPreparedListener { player ->
                player.isLooping = true
                if (player.videoWidth > 0) view.shape = player.videoHeight.toFloat() / player.videoWidth
                view.requestLayout()
                view.start()
            }
            view.setOnErrorListener { _, _, _ -> view.visibility = View.GONE; add(ui.note("This phone can’t play the video. You can still save it.", false), 8); true }
            view.setOnClickListener { if (view.isPlaying) view.pause() else view.start() }
            if (android.os.Build.VERSION.SDK_INT >= 29) add(ui.button("Save to this phone", icon = R.drawable.ic_down) { button -> save(video, file, button) }, 14)
            view.setVideoPath(file.path)
        }.setOnDismissListener { view.stopPlayback(); file.delete() }
    }

    private fun save(video: Video, file: File, button: View) {
        button.isEnabled = false
        val app = host.applicationContext
        thread(name = "video-save") {
            // The sheet can close and remove the file meanwhile. An open file stays readable.
            val saved = runCatching { file.inputStream().use { input -> Downloads.save(app, video.file, "video/mp4") { input.copyTo(it) } } }
            main.post {
                if (gone) return@post
                button.isEnabled = saved.isFailure
                saved.onSuccess { uri -> ui.tell("Timelapse saved", "Downloads/Footsy/${video.file}", "Share") {
                    host.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("video/mp4")
                        .putExtra(android.content.Intent.EXTRA_STREAM, uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION), null)) }
                }.onFailure { ui.tell("Couldn’t save the timelapse", "Check the free storage, then try again.") }
            }
        }
    }

    // ---- Print again ----

    private class Ready(val record: PrintParts.Record, val read: Map<Int, Spool>, val filaments: Filaments, val video: Boolean?)

    /** Everything is looked at now, not remembered: the file, the printer and its spools. Nothing starts here. */
    private fun again(print: PastPrint) {
        val sent = print.sent ?: return
        if (starting) return
        val known = host.mine.record(print.file)?.takeIf { it.made != null && it.sent.size == sent.size && kotlin.math.abs(it.sent.modified - sent.modified) <= 1 }
        val old = host.mine.record(print.file)
        val app = host.applicationContext
        var stopped = false
        val bar = ui.bar().apply { isIndeterminate = true }
        val word = ui.text("Looking at your printer", 15, look.soft)
        val wait = ui.sheet("Getting ready", closable = false) { close ->
            add(bar, 0, ui.dp(10))
            add(word, 8)
            add(ui.button("Cancel") { stopped = true; close() }, 14)
        }
        fun say(text: String, percent: Int?) = main.post { word.text = text; bar.isIndeterminate = percent == null; percent?.let { bar.progress = it } }
        SliceJobs.withPrinter(address, { link ->
            link.requireIdle()
            link.requireSame(sent)
            val record = known ?: check(app, link, sent, { stopped }, ::say).copy(model = old?.model)
            Ready(record, link.spools(), Filaments.load(app), if (record.made!!.timelapse) link.timelapse() else null)
        }) { result ->
            wait.dismiss()
            if (gone || stopped) return@withPrinter
            result.onSuccess { ready ->
                host.mine.remember(ready.record)
                val made = ready.record.made!!
                val spools = host.mine.remember(ready.read)
                val wrong = PrintStart.problems(made.used, made.colors, made.filaments, made.family, spools) { ready.filaments.of(it, made.family) }
                if (wrong.isEmpty()) ui.startSheet(pictures[key(print)], print.estimate?.let(::duration) ?: "Print again", print.grams, made.used, made.colors, spools, made, host.mine.coolPlate, ready.video) { begin(ready) }
                else stop(print, wrong.joinToString("\n"))
            }.onFailure { stop(print, (it as? PrinterProblem)?.message ?: "Footsy couldn’t check this file. Free some storage, then try again.") }
        }
    }

    /** Reads the file back and checks every line, as after slicing. */
    private fun check(app: android.content.Context, link: PrinterLink, sent: Sent, stopped: () -> Boolean, say: (String, Int?) -> Unit): PrintParts.Record {
        val file = File.createTempFile("again-", ".gcode", app.cacheDir)
        try {
            if (file.usableSpace < sent.size + (100L shl 20)) throw PrinterProblem("There is not enough free storage on this phone to check the file.")
            link.fetch(sent, file, stopped) { say("Reading the file, $it%", it) }
            say("Checking every line", null)
            val made = SlicedFor.read(file) ?: throw PrinterProblem("This file doesn’t say clearly what it was sliced for, so Footsy won’t start it. Slice the model again.")
            val result = GcodeCheck.run(file, made.used.map { it - 1 }.toSet(), made.family, made.sublayers)
            if (!result.passed) throw PrinterProblem("This file doesn’t pass today’s safety check, so Footsy won’t start it. Slice the model again.\n\n" + result.problems.first())
            return PrintParts.Record(sent, result.parts, result.fixed, made.copy(timelapse = result.timelapse))
        } finally { file.delete() }
    }

    /** Says what is in the way, with the model at hand for a new slice. */
    private fun stop(print: PastPrint, why: String) {
        val item = model(print) ?: return run { ui.tell("Not ready to print", why) }
        ui.sheet("Not ready to print", why) { close ->
            add(ui.button("OK", Ui.Kind.MAIN) { close() }, 8)
            add(ui.button("Open the model", icon = R.drawable.ic_cube) { close(); host.open(item) }, 10)
        }
    }

    private fun begin(ready: Ready) {
        if (starting) return
        starting = true
        val wait = ui.wait("Starting the print")
        SliceJobs.withPrinter(address, { link ->
            if (link.spools() != ready.read) throw PrinterProblem("The spools on the printer changed. Check them and try again.")
            link.start(ready.record.sent, ready.record.made!!.timelapse)
        }) { result ->
            starting = false
            wait.dismiss()
            if (gone) return@withPrinter
            val why = result.exceptionOrNull()
            // Only a start that certainly did not happen may be tried again, so everything else leads to the printer's status.
            if (why is PrinterProblem && why !is StartUnclear) ui.tell("The print did not start", why.message + "\n\nNothing was started.")
            else {
                host.follow(true)
                host.goHome()
                if (why != null) ui.tell("Look at the printer", why.message ?: "The print may be running.")
            }
        }
    }

    private companion object {
        val pictures = LruCache<String, Bitmap>(60)
        /** Also holds when the screen is turned while a start is on its way. */
        var starting = false
    }
}
