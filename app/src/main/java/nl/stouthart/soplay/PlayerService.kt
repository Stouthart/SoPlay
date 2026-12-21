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
import android.media.AudioManager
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
    private val server by lazy { Server({ connectivity.mobile(it) }, { document(it) }, app.events) { speaker.handle(it) } }
    private val search = Ssdp({ connectivity.mobile(it) }, { speaker.found(it) }) { speaker.announcement(it) }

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
        }

        override fun onLost(network: Network) {
            addresses = emptyList()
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
        override fun onReceive(c: Context, i: Intent) = app.player.outputGoing()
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

    /** False where Android refuses it, as a start from the background: the service ends. */
    private fun foreground(): Boolean = try {
        val n = notification()
        val id = if (n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) MEDIA_NOTE else PLAIN_NOTE
        startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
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
        foreground() // The notification's text, renewed; after the session, which the media controls show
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
        if (listening) unregisterReceiver(noisy)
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

    private fun notification(): Notification {
        val player = app.player
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stopped = player.state == PlayState.STOPPED
        val title = didl(player.meta, "dc:title")
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_speaker)
            .setContentTitle(if (stopped || title == null) getString(R.string.ready) else title)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
        // Android's media controls, where chosen: it shows them for a notification of this style that names the
        // session, and takes the track, the time and the buttons from the session. Not while nothing plays.
        if (!stopped && MediaControls.get(this)) {
            n.setStyle(Notification.MediaStyle().setMediaSession(app.presence.token))
            player.artSmall?.let { n.setLargeIcon(it) }
        }
        return n.build()
    }
}
