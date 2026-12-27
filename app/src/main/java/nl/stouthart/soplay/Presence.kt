package nl.stouthart.soplay

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.util.Log
import java.net.MalformedURLException
import java.net.URL

/**
 * What makes Android see SoPlay as the app that plays, so the play and pause keys come here: a headset's buttons, and
 * any app that sends those keys. Two things, both needed. A media session, which says what plays and takes the keys.
 * And a player Android itself knows of: it learns which app plays from the players opened through its public
 * classes, and the direct output's stream isn't one of those, so a public player stands in for it, with a moment
 * of silence, started and paused with the music.
 */
class Presence(context: Context, private val player: Player) {
    private data class Shown(val meta: String, val uri: String, val duration: Long, val picture: Bitmap?, val generation: Int)

    private val session = MediaSession(context, "SoPlay")
    private var standIn: AudioTrack? = null
    private var standRate = 0 // The music's rate the stand-in plays beside: 0 before the first is known
    private var shown: Shown? = null

    /** What ties a notification to this session: with it, Android shows its media controls for what plays. */
    val token: MediaSession.Token get() = session.sessionToken

    init {
        // The keys arrive on the main thread, which may not wait for a track to let go of its output: each takes its
        // turn as it arrives, so two keys in a row keep their order.
        fun act(what: () -> Unit) = player.soon(what)
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = act { player.play() }

            override fun onPause() = act { player.pause() }

            override fun onStop() = act { player.stop() }

            override fun onSkipToNext() = act { player.jump(0, 1) }

            override fun onSkipToPrevious() = player.previous()

            override fun onSeekTo(ms: Long) = act { player.seek(ms) }
        })
    }

    /** Tells Android what the player does now; on the main thread, at each change. */
    fun update() {
        val state = player.state
        val on = state != PlayState.STOPPED
        val playing = state == PlayState.PLAYING || state == PlayState.LOADING
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
        if (player.durationMs > 0) actions = actions or PlaybackState.ACTION_SEEK_TO
        if (player.has(1)) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (player.hasPrevious()) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(
                    when (state) {
                        PlayState.PLAYING -> PlaybackState.STATE_PLAYING
                        PlayState.LOADING -> PlaybackState.STATE_BUFFERING
                        PlayState.PAUSED -> PlaybackState.STATE_PAUSED
                        PlayState.STOPPED -> PlaybackState.STATE_STOPPED
                    },
                    player.positionMs,
                    if (state == PlayState.PLAYING) 1f else 0f,
                )
                .build(),
        )
        val meta = player.meta
        val picture = player.art
        val key = Shown(meta, player.uri, player.durationMs, picture, picture?.generationId ?: 0)
        if (key != shown) { // Only for another track: it is what a headset or a car shows
            shown = key
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, mediaTitle(meta, key.uri))
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, didl(meta, "dc:creator"))
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, didl(meta, "upnp:album"))
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, key.duration)
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, picture) // The media controls show it
                    .build(),
            )
        }
        if (session.isActive != on) session.isActive = on
        stand(playing, on)
    }

    /**
     * The stand-in player: playing with the music, paused with it, gone when the music is. It starts anew when the
     * music's rate is first known or changes (restartsStandIn).
     */
    private fun stand(playing: Boolean, on: Boolean) {
        try {
            var t = standIn
            if (!on) {
                t?.release()
                standIn = null
                standRate = 0
                return
            }
            if (t == null) {
                val silence = ByteArray(960) // 10 ms, mono, 16-bit, at 48 kHz
                t = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(48000)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(silence.size)
                    .build()
                t.write(silence, 0, silence.size)
                standIn = t
            }
            val started = t.playState == AudioTrack.PLAYSTATE_PLAYING
            val rate = player.playing?.rate ?: 0
            if (restartsStandIn(playing, started, rate, standRate)) {
                t.pause()
                t.play()
            } else if (playing && !started) {
                t.play()
            } else if (!playing && started) {
                t.pause()
            }
            if (playing && rate > 0) standRate = rate
        } catch (e: RuntimeException) { // Without it the music still plays; only the keys may go elsewhere.
            Log.w(TAG, "stand-in", e)
        }
    }
}

/** A title for notifications and other media controllers. For untitled streams, publish only the host. */
internal fun mediaTitle(meta: String, uri: String): String? {
    didl(meta, "dc:title")?.let { return it }
    val stream = streamUrl(uri) ?: return null
    // Read as playback reads it (URL): URI refuses a name such as radio_station.local, and the full address would show.
    return try {
        URL(stream).host.takeIf { it.isNotEmpty() }
    } catch (_: MalformedURLException) {
        null
    }
}

/**
 * Whether the stand-in, [started] beside music that plays, starts anew: when the music's [rate] is first known or
 * differs from [was]. The direct output's stream isn't a player Android knows of: a listener to playback notices,
 * as an app that sets the headphones' codec to the music's rate, then looks again.
 */
internal fun restartsStandIn(playing: Boolean, started: Boolean, rate: Int, was: Int) =
    playing && started && rate > 0 && rate != was

/**
 * Whether Android shows its media controls for what plays: the player among the notifications and on the lock
 * screen, with the track, a time bar and buttons. On until another choice is made. The play and pause keys come
 * here either way.
 */
object MediaControls {
    private fun prefs(c: Context) = c.getSharedPreferences("player", Context.MODE_PRIVATE)

    fun get(c: Context) = prefs(c).getBoolean("media_controls", true) // On, until a choice is made

    fun set(c: Context, on: Boolean) = prefs(c).edit().putBoolean("media_controls", on).apply()
}
