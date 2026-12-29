package nl.stouthart.soplay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.session.MediaSession
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.net.Inet4Address

private const val CHANNEL = "player"

// Android's own word of a volume change, and of muting, with the stream's kind: sent to every app, though not named
// in its public API.
const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
const val MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION"
const val STREAM_EXTRA = "android.media.EXTRA_VOLUME_STREAM_TYPE"

// The notification's two numbers: with the media controls, and plain. A change of number has Android take the other
// one away. Without that the media controls would stay: SoPlay asks for no permission to notify, so Android shows its
// media notifications alone, and drops a plain one that was to replace them under the same number.
private const val MEDIA_NOTE = 1
private const val PLAIN_NOTE = 2

/**
 * What keeps the app going with the screen off: there, in the foreground, while a track is loaded or the room is up
 * (App.wanted), and gone otherwise. While the room is up it is the speaker too: the server controllers talk to, and
 * the answer to their search. The player itself is the app's, and outlives it.
 */
class PlayerService : Service() {
    private val app get() = application as App
    private lateinit var speaker: Speaker

    /** The server couldn't take its port. */
    var portTaken = false
        private set

    private var serving = false // The room is on here: the server and the search's answer are up, or the port was taken
    private var listening = false // For Android's warning below
    private val connectivity: ConnectivityManager get() = getSystemService(ConnectivityManager::class.java)
    private val server by lazy { Server({ connectivity.shut(it) }, { document(it) }, app.events) { speaker.handle(it) } }
    private val search = Ssdp({ connectivity.shut(it) }, { speaker.found(it) }) { speaker.announcement(it) }

    // A search is heard on the networks there are as the listening starts (Ssdp): it starts anew when Wi-Fi or a
    // cable comes up later, or gets another address, and says it's here, at that address; it doesn't say it goes,
    // as the room stays. watching: these, and the volume below, are watched.
    private var watching = false
    private val networks = object : ConnectivityManager.NetworkCallback() {
        private var addresses = emptyList<Inet4Address>()

        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
            val now = link.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
            if (now == addresses) return
            addresses = now
            search.stop()
            search.start()
            app.listener?.run() // Settings names the address
        }

        override fun onLost(network: Network) {
            addresses = emptyList()
            app.listener?.run()
        }
    }

    // Wi-Fi hands a search of the network on to the app only while this is held.
    private val multicast by lazy {
        applicationContext.getSystemService(WifiManager::class.java).createMulticastLock("soplay:search").apply {
            setReferenceCounted(false)
        }
    }
    private val wake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "soplay:playing").apply {
            setReferenceCounted(false)
        }
    }

    // Android's warning that sound may move to the phone's speaker. The pause takes its turn with other commands.
    // It stays paused until play.
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = app.player.outputMoves()
    }

    // A device that music goes to as it comes, as a DAC plugged in or headphones that connect: paused too, not on at
    // that device's volume. A device Android had already isn't one: those there as this starts are known first, as
    // Android names them all once more as the callback is registered. Android letting go of the stream alone (the
    // player's revive) plays on.
    private val known = HashSet<Int>() // On the main thread
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            var came = false
            for (d in added) if (newOutput(known, d.id, d.type, d.isSink)) came = true
            if (came) app.player.outputMoves()
        }
    }

    // The volume, changed here or by the headphones, while the room is up: its controllers are told.
    private val volume = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getIntExtra(STREAM_EXTRA, -1) == AudioManager.STREAM_MUSIC) app.events.tell(RENDERING)
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        speaker = Speaker(this, app.id, app.player)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW))
        // In the foreground from here, not from the start command that follows: an end that comes in between, as for
        // a track that fails at once, then finds a service Android has what it asks of.
        if (!foreground()) return
        registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), RECEIVER_NOT_EXPORTED)
        val audio = getSystemService(AudioManager::class.java)
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapTo(known) { it.id }
        audio.registerAudioDeviceCallback(devices, Handler(Looper.getMainLooper()))
        listening = true
        app.service = this
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (app.service !== this || !app.wanted) { // Refused in onCreate, or no longer wanted by the time it started
            stopSelf()
            return START_NOT_STICKY
        }
        update()
        app.listener?.run()
        return START_NOT_STICKY
    }

    private var shown: Shown? = null // What the notification showed as it was last posted

    /**
     * False where Android refuses it, as a start from the background: the service ends. A notification that would
     * show what it shows already isn't posted again: a change it doesn't show, as a track's count of underruns, which
     * can come many times a second, posts none, and Android, which drops an app's notifications past about five a
     * second, doesn't drop the one that tells of the next track.
     */
    private fun foreground(): Boolean = try {
        val now = shows()
        if (now != shown) {
            val n = notification(now)
            val id = if (n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) MEDIA_NOTE else PLAIN_NOTE
            startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            shown = now
        }
        true
    } catch (e: Exception) {
        Log.w(TAG, "startForeground", e)
        stopSelf()
        false
    }

    /**
     * After a change of what plays, of the room setting or of Media controls, on the main thread: the speaker is up
     * while the room is (App.roomUp), the device awake while a track plays, and the notification says what plays.
     */
    fun update() {
        val room = app.roomUp
        if (room != serving) {
            serving = room
            if (room) {
                portTaken = !server.start()
                if (!portTaken) {
                    val changes = IntentFilter(VOLUME_CHANGED).apply { addAction(MUTE_CHANGED) }
                    registerReceiver(volume, changes, RECEIVER_NOT_EXPORTED)
                    multicast.acquire()
                    search.start()
                    val lan = NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                        .build()
                    connectivity.registerNetworkCallback(lan, networks, Handler(Looper.getMainLooper()))
                    watching = true
                }
            } else {
                silent()
            }
        }
        // Awake while a track loads or plays; a command still wakes the device while it sleeps.
        val state = app.player.state
        val busy = state == PlayState.LOADING || state == PlayState.PLAYING
        if (busy && !wake.isHeld) wake.acquire(12 * 60 * 60 * 1000L) else if (!busy && wake.isHeld) wake.release()
        // The notification's text, renewed where it changed; after the session, which the media controls show
        foreground()
    }

    /** The speaker goes: no answer to a search, no server. */
    private fun silent() {
        if (watching) {
            connectivity.unregisterNetworkCallback(networks)
            unregisterReceiver(volume)
        }
        watching = false
        search.stop(goodbye = true) // The room goes: a controller that listens lets it go at once
        if (multicast.isHeld) multicast.release()
        server.stop()
        portTaken = false
    }

    /**
     * The app swiped away from the recent apps: it is closed. The room shuts at once, its setting as it was, and
     * what plays or is paused stops, its place kept; with that, this ends. The room is up again when the screen next
     * shows.
     */
    override fun onTaskRemoved(root: Intent?) {
        app.closed = true
        app.player.rest() // In its turn: the room doesn't wait for it
        app.sync()
    }

    override fun onDestroy() {
        if (app.service === this) app.service = null
        if (serving) silent()
        if (listening) {
            unregisterReceiver(noisy)
            getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(devices)
        }
        if (wake.isHeld) wake.release()
        app.listener?.run()
        super.onDestroy()
    }

    /**
     * What a controller gets for a plain GET: the room's description, or the cover of one of the library's tracks,
     * which is a file in the Music folder: no other file of the device has a cover here.
     */
    private fun document(path: String): Document? {
        if (path == Speaker.DESCRIPTION) return Document(speaker.description().toByteArray(), XML)
        val track = coverTrack(path) ?: return null
        val id = trackId(track) ?: return null
        if (!MusicFolder.get(this).holds(this, setOf(id))) return null
        return localCoverFile(this, track)?.let { Document(it, "image/jpeg") }
    }

    /**
     * What the notification shows now: its title, and Android's media controls, where chosen: it shows them for a
     * notification that names the session, and takes the track, the time and the buttons from the session. Not while
     * nothing plays.
     */
    private fun shows(): Shown {
        val player = app.player
        val stopped = player.state == PlayState.STOPPED
        val title = if (stopped) {
            getString(R.string.ready)
        } else {
            mediaTitle(player.meta, player.uri) ?: getString(R.string.app_name)
        }
        if (stopped || !MediaControls.get(this)) return Shown(title)
        return Shown(title, app.presence.token, player.artSmall)
    }

    private fun notification(s: Shown): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_speaker)
            .setContentTitle(s.title)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
        s.session?.let { n.setStyle(Notification.MediaStyle().setMediaSession(it)) }
        s.cover?.let { n.setLargeIcon(it) }
        return n.build()
    }
}

/**
 * The kinds of device Android moves music to as they come: headphones, a DAC, a line out or a dock, Bluetooth
 * headphones or speakers. Not one it doesn't, as a call's headset or a screen recording's.
 */
private val TAKES_MUSIC = setOf(
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_LINE_ANALOG,
    AudioDeviceInfo.TYPE_LINE_DIGITAL,
    AudioDeviceInfo.TYPE_AUX_LINE,
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_DOCK,
    AudioDeviceInfo.TYPE_DOCK_ANALOG,
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_HEARING_AID,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
)

/**
 * Whether the device [id] that Android adds is a new output that music goes to: one of [type] that plays ([sink]), not
 * among those [known], which it joins. A device plugged in anew has a new id.
 */
internal fun newOutput(known: MutableSet<Int>, id: Int, type: Int, sink: Boolean) =
    known.add(id) && sink && type in TAKES_MUSIC

/** What the notification shows: its title, and with the media controls the session and the cover (the same picture). */
private data class Shown(val title: String, val session: MediaSession.Token? = null, val cover: Bitmap? = null)
