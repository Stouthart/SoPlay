package nl.stouthart.soplay

import android.Manifest.permission.ACCESS_LOCAL_NETWORK
import android.Manifest.permission.READ_MEDIA_AUDIO
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

/**
 * The Sonos room setting: on, controllers on the network find this device as a room and play to it. Off until
 * chosen: the app plays the device's own music without it.
 */
object Room {
    private fun prefs(c: Context) = c.getSharedPreferences("player", Context.MODE_PRIVATE)

    fun get(c: Context) = prefs(c).getBoolean("room", false)

    fun set(c: Context, on: Boolean) = prefs(c).edit().putBoolean("room", on).apply()
}

/**
 * What lasts as long as the app does: the player, with its queue, what tells Android of it, and the library. The
 * screen comes and goes over them, and so does the service, which is there while a track is loaded or the room is on.
 */
class App : Application() {
    lateinit var player: Player
        private set
    lateinit var presence: Presence
        private set
    lateinit var covers: Covers
        private set

    /** The room's id, the same on every start. */
    val id by lazy { speakerId(this) }

    /** The service while it runs, and the screen's hook for changes; both on the main thread. */
    var service: PlayerService? = null
    var listener: Runnable? = null

    /** The library as last read; null until it has been, and without access to the device's music. */
    var library: Library? = null
        private set

    /** The last read of the chosen folder failed: Android's index didn't answer. */
    var failed = false
        private set

    /** Android is looking through the Music folder at this app's asking ([rescan]). */
    var scanning = false
        private set

    /** The library is being read for the first time, or for another folder: there is none to show yet. */
    val reading get() = readers > 0 && library?.folder != MusicFolder.get(this)

    private val main = Handler(Looper.getMainLooper())
    private val reader = Executors.newSingleThreadExecutor { work -> Thread(work, "library").apply { isDaemon = true } }
    private var readers = 0
    private var generation = -1L // Android's count of changes to its index, as it stood at the last read

    /** The room's events: who follows what plays here and the volume, kept over a new start of the app; their times
     * run on while the device sleeps, as a controller's do. */
    val events = Events(now = { SystemClock.elapsedRealtime() })

    // From the player's own threads: everything that follows a change happens on the main one, the room's event too;
    // once for changes that come before it runs, as underruns on a weak Bluetooth link do, since it reads them all.
    private val changed = Runnable {
        events.tell(TRANSPORT)
        sync()
    }

    override fun onCreate() {
        super.onCreate()
        events.keep(File(filesDir, "followings")) // Before the room comes up: its first event goes to them
        covers = Covers(this)
        player = Player(this, id) { ms ->
            if (ms <= 0) main.removeCallbacks(changed)
            if (!main.hasCallbacks(changed)) main.postDelayed(changed, ms)
        }
        presence = Presence(this, player)
    }

    /** Swiped away from the recent apps, and the screen hasn't shown since: the room is shut. */
    @Volatile
    var closed = false

    /** Android 17 keeps an app off the local network until its user allows it. */
    val networkAllowed
        get() = Build.VERSION.SDK_INT < 37 || checkSelfPermission(ACCESS_LOCAL_NETWORK) == PERMISSION_GRANTED

    /** The screen has asked for the local network by itself, for a room already on: once while the app runs. */
    var networkAsked = false

    /** The room is to be up: its setting is on, the network is allowed, and the app isn't swiped away. */
    val roomUp get() = Room.get(this) && !closed && networkAllowed

    /** The service is wanted: the room is up, or a track is loaded. */
    val wanted get() = roomUp || player.state != PlayState.STOPPED

    /**
     * After a change of what plays or of the room setting, on the main thread: Android is told, the service starts or
     * ends as it is wanted, and the screen shows it.
     */
    fun sync() {
        presence.update()
        val s = service
        when {
            wanted && s == null -> try {
                startForegroundService(Intent(this, PlayerService::class.java))
            } catch (e: RuntimeException) { // Refused, as a start from the background is: it plays without
                Log.w(TAG, "start service", e)
            }
            !wanted && s != null -> stopService(Intent(this, PlayerService::class.java))
            else -> s?.update()
        }
        listener?.run()
    }

    val allowed get() = checkSelfPermission(READ_MEDIA_AUDIO) == PERMISSION_GRANTED

    /**
     * Reads the library when there is none yet, the folder is another, or Android's index has changed since; the
     * screen hears of it, after [then]. A read that fails changes nothing: what was read before stays, and the next
     * one tries again. On the main thread.
     */
    fun read(then: (() -> Unit)? = null) {
        if (!allowed) {
            if (then != null) {
                then()
                listener?.run()
            }
            return
        }
        val folder = MusicFolder.get(this)
        val unknown = getString(R.string.unknown)
        val various = getString(R.string.various_artists)
        readers++
        reader.execute {
            val now = try {
                MediaStore.getGeneration(this, folder.indexed) // Of the folder's volume: Android tells it per volume
            } catch (e: RuntimeException) {
                -1L
            }
            val skip = now >= 0 && now == generation && library?.folder == folder
            val fresh = if (skip) null else Library.read(this, folder, unknown, various)
            main.post {
                readers--
                // Another folder chosen meanwhile: this answer is none of its, and that folder's own read follows.
                if (folder == MusicFolder.get(this)) {
                    failed = !skip && fresh == null
                    if (fresh != null) {
                        generation = now
                        library = fresh
                        covers.again()
                    }
                }
                then?.invoke()
                listener?.run()
            }
        }
    }

    /**
     * Asks Android to look through the Music folder again and bring its index up to date, then reads the library:
     * for files that came in a way Android didn't notice, as a file copied with adb. Android walks every file of the
     * folder for it, so this is the owner's to ask for, not done at each start. The screen hears of its start, and
     * of its end once the library is read. On the main thread.
     */
    fun rescan() {
        if (scanning || !allowed) return
        val path = MusicFolder.get(this).file(this) ?: return
        scanning = true
        listener?.run()
        // Android's answer comes when it has been through the folder, on a thread of its own; with nothing where it
        // couldn't, which ends the same here.
        MediaScannerConnection.scanFile(this, arrayOf(path.path), null) { _, _ ->
            main.post { read { scanning = false } }
        }
    }
}
