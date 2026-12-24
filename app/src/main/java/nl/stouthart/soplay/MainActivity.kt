package nl.stouthart.soplay

import android.Manifest.permission.ACCESS_LOCAL_NETWORK
import android.Manifest.permission.READ_MEDIA_AUDIO
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.res.Configuration
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.SparseArray
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.net.Inet4Address

private const val PAGES = "pages" // In the screen's saved state: the pages open over the library, by their keys
private const val PLACE = "place:" // And before a key: where that page, under the one that shows, was scrolled to
private const val ASK_MUSIC = 1
private const val ASK_NETWORK = 2
private const val PICK_FOLDER = 3
private const val TICK_MS = 500L // How often the time shown moves on
private const val ASK_DP = 482 // A question is this wide at most
private const val ASK_SIDES_DP = 64 // And leaves this much of a narrower screen beside it
private const val STORAGE = "com.android.externalstorage.documents" // Whose folders the library can be read from

/**
 * The screen: one page at a time, the library first and each page opened from it over the one before, with Back to
 * return; over their foot the mini player, while there is a track. The player and the library are the app's (App), so the
 * screen only shows them and passes on what is tapped.
 */
class MainActivity : Activity() {
    val app get() = application as App
    val player get() = app.player

    /** Where the pages go. */
    lateinit var pages: FrameLayout
        private set

    /** Local network access was asked for, for the Sonos room, and not given. */
    var refused = false
        private set

    private lateinit var dock: View
    private lateinit var dockLine: ProgressBar
    private lateinit var dockArt: ImageView
    private lateinit var dockTitle: TextView
    private lateinit var dockBy: TextView
    private lateinit var dockPlay: ImageView
    private lateinit var dockPrevious: ImageView
    private lateinit var dockNext: ImageView

    private val stack = ArrayList<Page>() // The library, and what was opened over it; the last one shows
    private var made: Library? = null // The library the open pages were last held against
    private var asking: Dialog? = null // The last question put over a page
    private val main = Handler(Looper.getMainLooper())
    private val refresh = Runnable { show() }

    // The media volume changed, by the keys, the headphones or an app, while the screen is up: Now Playing's line says it.
    private val volumeChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getIntExtra(STREAM_EXTRA, -1) == AudioManager.STREAM_MUSIC) (stack.last() as? NowPage)?.volume()
        }
    }

    // A device came or went, as a USB DAC plugged in: Now Playing's line names where the music plays now, with its
    // volume there. Half a second later: Android moves the music over first.
    private val rerouted = Runnable { (stack.last() as? NowPage)?.volume() }
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = later()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = later()
        private fun later() {
            main.removeCallbacks(rerouted)
            main.postDelayed(rerouted, 500)
        }
    }
    private val ticker = object : Runnable {
        override fun run() {
            tick()
            main.postDelayed(this, TICK_MS)
        }
    }

    // Android's Back, while a page is open over the library: back to the one before. On the library it is Android's
    // own, which leaves the app.
    private val back = OnBackInvokedCallback { close() }
    private var backs = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        uprightOnPhone()
        setContentView(R.layout.activity_main)
        val behind: Behind = findViewById(R.id.pages)
        pages = behind
        dock = findViewById<Glass>(R.id.dock).also { it.behind = behind } // Glass over the page's foot
        // Taller than its 81dp at a large font size: the page's last row stays clear of it.
        dock.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot && dock.shown) stack.lastOrNull()?.foot(footRoom()) }
        dockLine = findViewById(R.id.dock_line)
        dockArt = findViewById(R.id.dock_art)
        dockTitle = findViewById(R.id.dock_title)
        dockBy = findViewById(R.id.dock_by)
        dockPlay = findViewById(R.id.dock_play)
        dockPrevious = findViewById(R.id.dock_previous)
        dockNext = findViewById(R.id.dock_next)
        dockArt.rounded(8)
        dockLine.max = 1000
        findViewById<View>(R.id.dock_now).setOnClickListener { open(NowPage(this)) }
        dockPlay.setOnClickListener { toggle() }
        dockPrevious.setOnClickListener { step(-1) }
        dockNext.setOnClickListener { step(1) }
        skips()
        stack.add(LibraryPage(this))
        // The pages that were open, where Android rebuilds the screen, as for a new Appearance: those the library
        // still has.
        b?.getStringArrayList(PAGES)?.forEach { key -> page(key)?.let(stack::add) }
        for (page in stack.dropLast(1)) b?.getSparseParcelableArray(PLACE + page.key, Parcelable::class.java)?.let {
            page.show() // Its rows first: a list has no place without them
            page.view.restoreHierarchyState(it)
        }
        front()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putStringArrayList(PAGES, ArrayList(stack.drop(1).map { it.key }))
        // Android keeps the place of the page on the screen; those under it aren't on it.
        for (page in stack.dropLast(1)) out.putSparseParcelableArray(PLACE + page.key, SparseArray<Parcelable>().also(page.view::saveHierarchyState))
    }

    override fun onStart() {
        super.onStart()
        app.listener = refresh
        app.read() // What Android's index has by now
        app.closed = false // A room that a swipe away shut is up again
        app.sync() // The room, if it is on, from the first time the screen shows; and this screen
        // A room already on may lack the local network, as after an upgrade to Android 17, with no tap to ask for it
        if (Room.get(this) && !app.networkAllowed && !app.networkAsked) {
            app.networkAsked = true
            askNetwork()
        }
        main.post(ticker)
        registerReceiver(volumeChanged, IntentFilter(VOLUME_CHANGED).apply { addAction(MUTE_CHANGED) }, RECEIVER_NOT_EXPORTED)
        getSystemService(AudioManager::class.java).registerAudioDeviceCallback(devices, main)
    }

    // In front again: the output's rate may be another by now, set in another app.
    override fun onResume() {
        super.onResume()
        player.reread()
    }

    override fun onStop() {
        if (app.listener === refresh) app.listener = null
        main.removeCallbacks(ticker)
        unregisterReceiver(volumeChanged)
        getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(devices)
        main.removeCallbacks(rerouted)
        super.onStop()
    }

    override fun onDestroy() {
        asking?.dismiss() // Its window goes with the screen's
        super.onDestroy()
    }

    /** The page a saved key names; null for one whose album, artist, genre or playlist the library hasn't got. */
    private fun page(key: String): Page? {
        val library = app.library
        val name = key.substringAfter(':')
        return when (key.substringBefore(':')) {
            "settings" -> SettingsPage(this)
            "now" -> NowPage(this)
            "queue" -> QueuedPage(this)
            "album" -> library?.albums?.firstOrNull { it.id.toString() == name }?.let { AlbumPage(this, it) }
            "artist" -> library?.artists?.firstOrNull { it.name == name }?.let { AlbumsPage(this, it) }
            "genre" -> library?.genres?.firstOrNull { it.name == name }?.let { GenrePage(this, it) }
            "playlist" -> library?.playlists?.firstOrNull { it.path == name }?.let { PlaylistPage(this, it) }
            else -> null
        }
    }

    // The screen got another size, as a tablet in a split one does: the head has the level above, or the room for it no more.
    override fun onConfigurationChanged(to: Configuration) {
        super.onConfigurationChanged(to)
        stack.last().above(stack.getOrNull(stack.size - 2)?.name)
        skips()
    }

    /** The mini player has Play alone on a phone upright, as Deck's there; Previous and Next beside it from [BOTH_DP]. */
    private fun skips() {
        val room = resources.configuration.screenWidthDp >= BOTH_DP
        dockPrevious.shown = room
        dockNext.shown = room
    }

    /**
     * The library was read anew, as after Rescan: an open album or list that is another in it is made again from it,
     * and one it hasn't got closes. One that is as it was stays, scrolled to where it was. True when any changed.
     */
    private fun renew(): Boolean {
        val library = app.library
        if (library == null || library === made) return false
        made = library
        var changed = false
        for (i in stack.size - 1 downTo 1) {
            val old = stack[i]
            if (old.current(library)) continue
            val fresh = page(old.key)
            if (fresh == null) stack.removeAt(i) else stack[i] = fresh
            changed = true
        }
        return changed
    }

    /** Opens [page] over the one that shows. */
    fun open(page: Page) {
        stack.add(page)
        front()
    }

    /** Back to the page before; with [page], only while that one is the page that shows. */
    fun close(page: Page? = null) {
        if (stack.size < 2 || (page != null && stack.last() !== page)) return
        stack.removeAt(stack.size - 1)
        front()
    }

    /** To the library: every page over it closes. */
    fun home() {
        if (stack.size < 2) return
        stack.subList(1, stack.size).clear()
        front()
    }

    /** The library's list that shows, so the one a page opened from it was reached through (LibraryPage.kind). */
    val libraryKind get() = (stack.first() as LibraryPage).kind

    /** To the library's list [kind]: every page over it closes. */
    fun toLibrary(kind: Int) {
        (stack.first() as LibraryPage).choose(kind)
        home()
    }

    /** Asks before the queue is cleared, as Deck and the Sonos app do: what plays from it stops. */
    fun askClear() {
        val p = player
        val d = Dialog(this, R.style.Ask)
        d.setContentView(R.layout.ask_clear)
        val ask = getString(R.string.clear_ask)
        d.findViewById<TextView>(R.id.ask_text).text =
            if (p.queued && p.state != PlayState.STOPPED) "$ask ${getString(R.string.clear_stops)}" else ask
        d.findViewById<View>(R.id.ask_close).setOnClickListener { d.dismiss() }
        d.findViewById<View>(R.id.ask_cancel).setOnClickListener { d.dismiss() }
        d.findViewById<View>(R.id.ask_ok).setOnClickListener {
            d.dismiss()
            p.soon { p.clear() }
        }
        val screen = resources.displayMetrics
        val wide = minOf((ASK_DP * screen.density).toInt(), screen.widthPixels - (ASK_SIDES_DP * screen.density).toInt())
        d.show()
        d.window?.apply { // In the middle of the screen on every device: One UI would put it at the foot
            setLayout(wide, WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
        asking = d
    }

    /** Puts the last page opened on the screen. */
    private fun front() {
        pages.removeAllViews()
        pages.addView(stack.last().view)
        stack.last().above(stack.getOrNull(stack.size - 2)?.name)
        val deep = stack.size > 1
        if (deep != backs) {
            backs = deep
            if (deep) {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
            } else {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
            }
        }
        show()
    }

    /** Play, or Pause while a track plays or loads; in its turn, the screen doesn't wait. */
    fun toggle() {
        val p = player
        p.soon { if (p.state == PlayState.PLAYING || p.state == PlayState.LOADING) p.pause() else p.play() }
    }

    /** To the queue's next track (1), or Previous (-1): see Player.previous. */
    fun step(by: Int) {
        val p = player
        if (by < 0) p.previous() else p.soon { p.jump(0, by) }
    }

    /** The room the mini player takes over a page's foot: its 81dp, or its own height where its text makes it taller. */
    private fun footRoom() = maxOf(resources.getDimensionPixelSize(R.dimen.dock), dock.height)

    /** What plays, the library or a setting changed: the mini player and the page that shows, anew. */
    private fun show() {
        val top = stack.last()
        if (renew()) {
            if (stack.last() !== top) return front() // Another page shows; this runs again from there
            top.above(stack.getOrNull(stack.size - 2)?.name)
        }
        val p = player
        val page = stack.last()
        dock.shown = page.docked && p.uri.isNotEmpty()
        page.foot(if (dock.shown) footRoom() else 0)
        if (dock.shown) {
            dockTitle.text = p.title()
            val by = p.by()
            dockBy.text = by
            dockBy.shown = by.isNotEmpty()
            val picture = p.art
            if (picture != null) dockArt.setImageBitmap(picture) else dockArt.setImageResource(R.drawable.cover_none)
            val playing = p.state == PlayState.PLAYING || p.state == PlayState.LOADING
            dockPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            dockPlay.contentDescription = getString(if (playing) R.string.pause else R.string.play)
            dockPrevious.able(p.hasPrevious())
            dockNext.able(p.has(1))
        }
        page.show()
        tick()
    }

    /** The time moved on: how far the track is, on the mini player and on the page that shows it. */
    private fun tick() {
        if (dock.shown) {
            val length = player.lengthMs()
            dockLine.progress = if (length > 0) (player.positionMs * 1000 / length).toInt() else 0
        }
        stack.last().tick()
    }

    /**
     * The Wi-Fi's own IPv4 address, or none: not one of mobile data or a VPN, where the room doesn't answer. The
     * network in use first; with a VPN on, that is the VPN's, and the Wi-Fi under it comes next.
     */
    @Suppress("DEPRECATION") // All networks as they are now, as shut() reads them
    fun address(): String? {
        val c = getSystemService(ConnectivityManager::class.java)
        return (listOf(c.activeNetwork) + c.allNetworks).asSequence().mapNotNull { c.getLinkProperties(it) }
            .flatMap { it.linkAddresses }.map { it.address }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress && !c.shut(it) }?.hostAddress
    }

    /** Asks for the device's music. */
    fun askMusic() = requestPermissions(arrayOf(READ_MEDIA_AUDIO), ASK_MUSIC)

    /**
     * Turns the Sonos room on. Android 17 keeps an app off the local network until its user allows it, and nothing
     * would reach the room: that is asked first, and the room is on once it is given.
     */
    fun roomOn() = if (app.networkAllowed) room(true) else askNetwork()

    @SuppressLint("InlinedApi") // Reached without the network allowed alone, so on Android 17 or later
    private fun askNetwork() = requestPermissions(arrayOf(ACCESS_LOCAL_NETWORK), ASK_NETWORK)

    fun room(on: Boolean) {
        refused = false
        Room.set(this, on)
        app.sync()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        val answer = results.firstOrNull() ?: return show() // An interrupted request isn't a refusal
        val given = answer == PERMISSION_GRANTED
        when (code) {
            ASK_MUSIC -> when {
                given -> app.read()
                // Refused for good, and Android no longer asks: its own page for the app has the switch.
                !shouldShowRequestPermissionRationale(READ_MEDIA_AUDIO) -> appPage()
            }
            ASK_NETWORK -> if (given) room(true) else networkRefused()
        }
        show()
    }

    /** Android's own page for the app, where a permission refused for good has its switch. */
    private fun appPage() =
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    /** The local network refused: Settings says so, and where it was refused for good, Android's page for the app opens. */
    @SuppressLint("InlinedApi") // Asked on Android 17 or later alone (askNetwork)
    private fun networkRefused() {
        refused = true
        if (!shouldShowRequestPermissionRationale(ACCESS_LOCAL_NETWORK)) appPage()
    }

    /** Android's folder picker, for the Music folder; its answer comes to onActivityResult. */
    fun chooseFolder() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FOLDER)

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val picked = data?.data
        if (code != PICK_FOLDER || result != RESULT_OK || picked == null) return
        // A folder of the device's storage or of a card in it: what Android's index of music covers.
        val folder = if (picked.authority == STORAGE) folderOf(DocumentsContract.getTreeDocumentId(picked)) else null
        if (folder == null) {
            Toast.makeText(this, R.string.not_a_folder, Toast.LENGTH_LONG).show()
            return
        }
        // Another folder: what is open under Settings is of the one before, so Back goes to the library.
        if (folder != MusicFolder.get(this) && stack.size > 2) stack.subList(1, stack.size - 1).clear()
        MusicFolder.set(this, folder)
        app.read()
        show()
    }
}
