package org.footsy.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import java.util.concurrent.Executors

/** Moves between the screens and owns what they share: the open model, the printer and the recent models. */
class MainActivity : Activity() {
    internal val worker = Executors.newSingleThreadExecutor()
    internal val ui by lazy { Ui(this) }
    internal val mine by lazy { MyPrinter(this) }
    internal val recents by lazy { Recents(this) }
    internal val sheets by lazy { PrinterSheets(this) }
    internal val more by lazy { MoreSheets(this) }
    internal val watch by lazy { PrinterWatch(mine, { home?.refreshPrinter(); follow(); ask() }, { model?.spoolsRead() }, { sheets.alarm() },
        { ui.tell("That didn’t work", it) }) }

    internal data class Session(val project: Project, val export: CreatorExport?, val item: Recents.Item)
    private enum class At { HOME, MODEL, LAYERS, CAMERA, SHOP, HISTORY }
    /** A file that is being read. It outlives a turned screen, and the last screen gets the result. Main thread only. */
    private class Opening(val source: Uri) {
        var result: Result<Session>? = null
        var item: Recents.Item? = null
        var receiver: ((Opening) -> Unit)? = null
    }
    private data class Kept(val session: Session?, val at: At, val plate: Int, val opening: Opening?, val pages: Bundle?, val shopped: Boolean, val download: ShopDownload?)
    private var shop: ShopScreen? = null
    /** Where the user was on MakerWorld. */
    private var pages: Bundle? = null
    /** The open model came from there, so Back returns to it. */
    private var shopped = false
    internal var download: ShopDownload? = null
    private var session: Session? = null
    internal val item get() = session?.item
    private var at = At.HOME
    private var home: HomeScreen? = null
    private var model: ModelScreen? = null
    private var layers: LayerScreen? = null
    /** The file that is opening right now. A result for any other one is dropped. */
    private var opening: Opening? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Output left behind by an earlier process that was killed.
        if (SliceJobs.input == null) SliceJobs.clear(this)
        ProjectReader.clean(cacheDir)
        val kept = lastNonConfigurationInstance as? Kept
        pages = kept?.pages ?: savedInstanceState?.getBundle("pages")
        shopped = kept?.shopped == true
        download = kept?.download
        if (kept?.opening != null) wait(kept.opening)
        else if (kept?.session != null) {
            session = kept.session
            model = ModelScreen(this, kept.session, kept.plate)
            when (kept.at) { At.HOME -> goHome(); At.MODEL -> showModel(); At.LAYERS -> { showModel(); showLayers() }; At.CAMERA -> showCamera(); At.SHOP -> showShop(); At.HISTORY -> showHistory() }
        } else {
            if (kept?.at == At.CAMERA) showCamera() else if (kept?.at == At.HISTORY) showHistory() else if (kept?.at == At.SHOP || savedInstanceState?.getBoolean("shop") == true) showShop() else goHome()
            val unfinished = savedInstanceState?.getString("opening")
            if (savedInstanceState == null) receive(intent)
            else if (unfinished != null) open(Uri.parse(unfinished))
            else recents.find(savedInstanceState.getString("model"))?.let(::open)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        opening?.let { outState.putString("opening", it.source.toString()) }
        if (at == At.MODEL || at == At.LAYERS) outState.putString("model", session?.item?.id)
        shop?.let { pages = it.save() }
        outState.putBundle("pages", pages)
        outState.putBoolean("shop", at == At.SHOP)
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Platform retention for the open model")
    override fun onRetainNonConfigurationInstance(): Any? =
        Kept(session, at, model?.plate ?: 0, opening, shop?.save() ?: pages, shopped, download?.also { it.changed = null })

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == PrintAlerts.SHOW_DEVICE) { if (opening == null && at != At.HOME) showDevice() }
        else receive(intent)
    }

    /** A 3MF that another app hands over, for example a finished download. */
    private fun receive(intent: Intent?) {
        val uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            @Suppress("DEPRECATION")
            Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
            else -> null
        } ?: return
        if (uri.scheme == "content") open(uri)
        else ui.tell("Couldn’t open this file", "The other app didn’t share the file itself. Open it from Footsy instead.")
    }

    fun pick() {
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(pick, 1)
    }

    @Deprecated("Platform document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode == 1 && resultCode == RESULT_OK && uri.scheme == "content") open(uri)
    }

    private fun open(uri: Uri): Unit = if (uri.scheme == "file") recents.list().firstOrNull { it.uri == uri }?.let(::open) ?: Unit else load(uri) {
        val name = runCatching { contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
        requireNotNull(contentResolver.openInputStream(uri)).use { recents.add(it, name ?: "Model") }
    }

    internal fun open(item: Recents.Item) {
        if (session?.item?.id == item.id && model != null) showModel()
        else load(item.uri) { item.also { it.touch(null) } }
    }

    internal fun forget(item: Recents.Item) {
        if (session?.item?.id == item.id) unless { close(); item.remove(); home?.refreshRecent() }
        else { item.remove(); home?.refreshRecent() }
    }

    /** Leaving the open model drops its slice, so ask while one is being made or sent. */
    private fun unless(run: () -> Unit) {
        val sending = (SliceJobs.state as? SliceJobs.Done)?.sending != null
        if (!SliceJobs.working && !sending) run()
        else ui.list(if (sending) "A file is on its way to your printer" else "Footsy is still slicing",
            "Continuing stops that. Your model is not changed.", listOf(
                Ui.Item("Stop and continue", icon = R.drawable.ic_close) { run() },
                Ui.Item("Keep going", icon = R.drawable.ic_check) { if (model != null) showModel() }))
    }

    private fun close() {
        SliceJobs.clear(this)
        session = null
        model = null
        layers = null
    }

    private fun load(source: Uri, shop: Boolean = false, read: () -> Recents.Item) = unless {
        close()
        download?.cancel()
        download = null
        if (shop) this.shop?.pause() else putShopAway()
        shopped = shop
        val job = Opening(source)
        wait(job)
        val app = applicationContext
        kotlin.concurrent.thread(name = "open-model") {
            var item: Recents.Item? = null
            val result = runCatching {
                item = read()
                val (project, export) = CreatorExport.inspect(app, item!!.uri)
                if (project.plates.isEmpty()) throw Unreadable(project.previewIssue)
                if (!item!!.picture.isFile) runCatching { item!!.keep(PlatePicture.fit(
                    PlatePicture.draw(project, project.plates.first { it.printing.isNotEmpty() }, project.rows), 360, 360)) }
                Session(project, export, item!!)
            }
            android.os.Handler(mainLooper).post {
                job.item = item
                job.result = result
                job.receiver?.invoke(job)
            }
        }
    }

    private fun wait(job: Opening) {
        opening = job
        at = At.HOME
        home = null
        cover(FrameLayout(this).apply {
            setBackgroundColor(ui.look.ground)
            at(ui.busy(getString(R.string.opening_project)), Gravity.CENTER)
        }) { opening = null; leave() }
        job.receiver = ::opened
        if (job.result != null) opened(job)
    }

    private fun opened(job: Opening) {
        if (isDestroyed || isFinishing || job !== opening) return
        opening = null
        job.result!!.onSuccess {
            session = it
            it.export?.let { export -> mine.follow(export, true) }
            model = ModelScreen(this, it, 0)
            showModel()
        }.onFailure { problem ->
            job.item?.remove()
            leave()
            ui.tell("Couldn’t open this model", (problem as? Unreadable)?.message
                ?: "Footsy opens 3MF projects made with Bambu Studio or OrcaSlicer, up to 128 MiB. On MakerWorld, choose the 3MF download.")
        }
    }
    private class Unreadable(message: String?) : Exception(message ?: "Its models are missing or use something Footsy can’t read yet.")

    // ---- MakerWorld ----

    /** The website where the user left it, or at [page]. */
    internal fun showShop(page: String? = null) {
        at = At.SHOP
        home = null
        layers = null
        val screen = shop ?: ShopScreen(this, pages).also { shop = it }
        screen.resume()
        page?.let(screen::visit)
        cover(tabs(screen)) { if (!screen.back()) showDevice() }
    }
    /** The website waits in the background, so the way back leads to the same spot. A download goes on. */
    internal fun showDevice() {
        shopped = false
        goHome()
    }
    /** The two main screens, with a bar to switch between them. */
    private fun tabs(screen: View) = TabScreen(ui, screen, listOf(
        TabScreen.Tab("MakerWorld", R.drawable.ic_cube, at == At.SHOP) { if (at != At.SHOP) showShop() },
        TabScreen.Tab("Device", R.drawable.ic_printer, at == At.HOME) { if (at != At.HOME) showDevice() }))
    /** Remembers the page and gives back the memory of the website. */
    private fun putShopAway() {
        val screen = shop ?: return
        pages = screen.save()
        screen.pause()
        shop = null
        screen.drop()
    }
    internal fun openFromShop(item: Recents.Item) {
        load(item.uri, true) { item.also { it.touch(null) } }
    }
    /** From a model back to where it came from. */
    internal fun leave() { if (shopped) showShop() else goHome() }

    internal fun goHome() {
        at = At.HOME
        shop?.pause()
        layers = null
        home = HomeScreen(this)
        cover(tabs(home!!), null)
    }

    internal fun showCamera() {
        at = At.CAMERA
        shop?.pause()
        home = null
        layers = null
        cover(CameraScreen(this), ::goHome)
    }

    internal fun showHistory() {
        val address = mine.address ?: return run { goHome(); sheets.address { showHistory() } }
        at = At.HISTORY
        shop?.pause()
        home = null
        layers = null
        cover(HistoryScreen(this, address), ::goHome)
    }

    private fun showModel() {
        at = At.MODEL
        home = null
        layers = null
        val screen = model ?: return goHome()
        cover(screen) { if (!screen.back()) leave() }
    }

    internal fun showLayers() {
        val done = SliceJobs.state as? SliceJobs.Done ?: return
        val open = session ?: return
        val input = SliceJobs.input ?: return
        val file = done.paths ?: return
        if (input.project !== open.project) return
        at = At.LAYERS
        layers = LayerScreen(this, input, file, ::showModel)
        cover(layers!!, ::showModel)
    }

    /** Runs with the saved printer address, and asks for it first when there is none. */
    internal fun printer(then: (String) -> Unit) {
        mine.address?.let(then) ?: sheets.address { mine.address?.let(then) }
    }
    /** Inputs stay fixed while the engine works on them. */
    internal fun slicing(active: Boolean) {
        if (active && at != At.SHOP) putShopAway() // Orca needs the memory more.
        model?.lock(active)
    }

    // ---- Alerts about a print ----

    private var allowed: (() -> Unit)? = null
    /** Turns the alerts on, once Android and the user agree. */
    internal fun alerts(on: Boolean, then: () -> Unit) {
        if (!on) { mine.alerts = false; PrintAlerts.stop(this); return then() }
        fun use() { mine.alerts = true; follow(); then() }
        if (PrintAlerts.allowed(this)) return use()
        allowed = ::use
        if (android.os.Build.VERSION.SDK_INT >= 33 && !asked) { asked = true; requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2) }
        else blocked()
    }
    private var asked = false
    private fun blocked() = ui.tell("Notifications are off", "Android doesn’t let Footsy show notifications. Turn them on in the settings, then come back.", "Open the settings") {
        runCatching { startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)) } }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != 2) return
        if (PrintAlerts.allowed(this)) allowed?.invoke().also { allowed = null } else blocked()
    }
    /** From here on the alerts look after the print themselves, also when Footsy is closed. */
    internal fun follow(started: Boolean = false) {
        val print = watch.status?.takeIf { it.active }
        if (print != null || started) PrintAlerts.follow(this, mine, print?.file)
    }

    /** A button on the notification about empty filament. The question waits until the printer has answered. */
    private fun ask() {
        val what = intent?.takeIf { it.action == PrintAlerts.SHOW_DEVICE }?.getIntExtra(PrintAlerts.ASK, 0) ?: 0
        if (what == 0 || !watch.fresh) return
        intent.removeExtra(PrintAlerts.ASK)
        if (what == 1) sheets.load() else sheets.switch()
    }

    private var unregisterBack: (() -> Unit)? = null
    private var back: (() -> Unit)? = null

    /** Show one screen. Without [close], Back leaves the app. Older versions use onKeyUp. */
    private fun cover(screen: View, close: (() -> Unit)?) {
        unregisterBack?.invoke()
        unregisterBack = null
        back = close
        if (close != null && android.os.Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback { close() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            unregisterBack = { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
        }
        setContentView(screen)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val close = back
        if (android.os.Build.VERSION.SDK_INT < 33 && keyCode == KeyEvent.KEYCODE_BACK && !event.isCanceled && close != null) {
            close()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        model?.view?.onResume()
        layers?.view?.onResume()
        if (at == At.SHOP) shop?.resume()
        PrintAlerts.visible = { at == At.HOME }
        PrintAlerts.seen(this)
        // Back from Android's settings.
        if (allowed != null && PrintAlerts.allowed(this)) allowed?.invoke().also { allowed = null }
        watch.start()
    }
    override fun onPause() {
        watch.stop()
        PrintAlerts.visible = null
        model?.view?.onPause()
        layers?.view?.onPause()
        shop?.pause()
        super.onPause()
    }
    /** The website is the first thing to go when Android runs short of memory. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level != TRIM_MEMORY_UI_HIDDEN && at != At.SHOP) putShopAway()
    }
    override fun onDestroy() {
        worker.shutdownNow()
        if (isFinishing) download?.cancel()
        shop?.drop()
        super.onDestroy()
    }
}
