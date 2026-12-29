package nl.stouthart.soplay

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import kotlin.math.roundToInt

/**
 * The search target SoPlay answers to: SoLite's, the app it grew from, so a controller that finds that one finds this
 * one, and no other does.
 */
const val SEARCH_TARGET = "urn:stouthart-nl:device:SoLite:1"

/** The device's own name, as its owner set it; its model where none is set. */
fun deviceName(context: Context): String =
    Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL

/** A speaker's kind of id, the same on every start: drawn once, then kept. */
fun speakerId(context: Context): String {
    val prefs = context.getSharedPreferences("speaker", Context.MODE_PRIVATE)
    val own = prefs.getString("id", null)
        ?: String.format(java.util.Locale.ROOT, "%012X", java.security.SecureRandom().nextLong() and 0xFFFFFFFFFFFFL)
            .also { prefs.edit().putString("id", it).apply() }
    return "RINCON_${own}0$PORT"
}

/**
 * A controller's UpdateID [seen] is the queue's [version] now: its page of the queue still says which track is where.
 * None, or 0, asks for no check.
 */
internal fun asSeen(seen: String?, version: Int) = seen.isNullOrEmpty() || seen == "0" || seen.toIntOrNull() == version

private const val NAME_AGE_MS = 5_000L
private const val PAGE = 100 // Tracks in one Browse of the queue at most, as a speaker gives

/**
 * The speaker a controller sees: the commands a Sonos speaker takes for playing an address or its queue, its
 * position and the volume, answered for this device. A room by itself: it never joins a group.
 */
class Speaker(private val context: Context, private val id: String, private val player: Player) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val stream = AudioManager.STREAM_MUSIC

    /** The device's own name, as its owner set it. */
    val name: String by lazy { deviceName(context) }

    /** Where this device describes itself, at the address the asker reached it on. */
    private fun location(local: String) = "http://$local:$PORT$DESCRIPTION"

    /** The description a controller reads to name the room and its model. */
    fun description() = "<?xml version=\"1.0\"?><root xmlns=\"urn:schemas-upnp-org:device-1-0\"><specVersion><major>1</major>" +
        "<minor>0</minor></specVersion><device><deviceType>$SEARCH_TARGET</deviceType><friendlyName>${escape(name)}</friendlyName>" +
        "<manufacturer>Stouthart</manufacturer><modelName>SoPlay</modelName><displayName>SoPlay</displayName>" +
        "<roomName>${escape(name)}</roomName><UDN>uuid:$id</UDN></device></root>"

    // What Android names the output, asked again after five seconds: a controller asks where the track is every few
    // seconds, and the answer changes when a device is plugged in or out, not between two such questions.
    private var outputNamed = ""
    private var outputNamedAt = -NAME_AGE_MS

    private fun outputNameNow(): String = synchronized(this) {
        val now = SystemClock.elapsedRealtime()
        if (now - outputNamedAt >= NAME_AGE_MS) {
            outputNamed = outputName(audio).orEmpty()
            outputNamedAt = now
        }
        outputNamed
    }

    /** The room's announcement: here, reached at [local], or going, for none. */
    fun announcement(local: String?) = ssdpNotice(id, local?.let { location(it) })

    /** The answer to a search for [SEARCH_TARGET]. */
    fun found(local: String) = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: ${location(local)}\r\n" +
        "SERVER: Android UPnP/1.0 SoPlay/${BuildConfig.VERSION_NAME}\r\nST: $SEARCH_TARGET\r\nUSN: uuid:$id::$SEARCH_TARGET\r\n\r\n"

    fun handle(call: Call): Reply = when (call.service) {
        // A command takes one turn for all of it: where "next" is, or the place a seek counts from, is read in the
        // same turn as the change, and the answer tells of that change. What only asks doesn't wait for a turn.
        "AVTransport" -> if (call.action.startsWith("Get")) transport(call) else player.inTurn {
            // A command on its way as the room shut has its turn after that: refused, so it starts nothing.
            if ((context.applicationContext as App).roomUp) transport(call) else Reply.error(501)
        }
        "RenderingControl" -> rendering(call)
        "ContentDirectory" -> directory(call)
        "ZoneGroupTopology" -> when (call.action) {
            "GetZoneGroupAttributes" -> Reply.ok(
                "CurrentZoneGroupName" to name,
                "CurrentZoneGroupID" to "$id:1",
                "CurrentZonePlayerUUIDsInGroup" to id,
                "CurrentMuseHouseholdId" to "",
            )
            // The household as this device is it: one group of one room.
            "GetZoneGroupState" -> Reply.ok(
                "ZoneGroupState" to "<ZoneGroupState><ZoneGroups><ZoneGroup Coordinator=\"$id\" ID=\"$id:1\">" +
                    "<ZoneGroupMember UUID=\"$id\" Location=\"${escape(location(call.local))}\" ZoneName=\"${escape(name)}\"/>" +
                    "</ZoneGroup></ZoneGroups></ZoneGroupState>",
            )
            else -> Reply.error(401)
        }
        "DeviceProperties" -> when (call.action) {
            "GetZoneInfo" -> Reply.ok(
                "SerialNumber" to id.removePrefix("RINCON_"),
                "SoftwareVersion" to BuildConfig.VERSION_NAME,
                "DisplaySoftwareVersion" to BuildConfig.VERSION_NAME,
                "HardwareVersion" to android.os.Build.MODEL,
                "IPAddress" to call.local,
                "MACAddress" to "",
                "CopyrightInfo" to "",
                "ExtraInfo" to "",
                "HTAudioIn" to "0",
                "Flags" to "0",
            )
            else -> Reply.error(401)
        }
        else -> Reply.error(401) // Invalid action
    }

    /**
     * Whether the device's own files among [uris] are all the library's: in the Music folder. A controller plays no
     * other file of the device, whatever its number in Android's index.
     */
    private fun shared(uris: List<String>): Boolean {
        val own = uris.mapNotNull(::trackId).toSet()
        return own.isEmpty() || MusicFolder.get(context).holds(context, own)
    }

    private fun transport(call: Call): Reply = when (call.action) {
        "SetAVTransportURI" -> {
            val uri = call.arg("CurrentURI")
            when {
                uri == null -> Reply.error(402)
                uri != player.queueUri && playable(uri) == null -> Reply.error(714) // Not a playable kind
                !shared(listOf(uri)) -> Reply.error(714) // A file of the device that isn't the library's
                else -> {
                    player.set(uri, call.arg("CurrentURIMetaData").orEmpty())
                    Reply.ok()
                }
            }
        }
        "Play" -> when {
            player.play() -> Reply.ok()
            playable(player.uri) == null -> Reply.error(701) // Nothing to play
            else -> Reply.error(501) // Action failed: Android refused the audio, as another app holds it
        }
        "Pause" -> {
            player.pause()
            Reply.ok()
        }
        "Stop" -> {
            player.stop()
            Reply.ok()
        }
        "Next" -> if (player.jump(0, 1)) Reply.ok() else Reply.error(711) // As a speaker answers past the queue's end
        "Previous" -> if (player.jump(0, -1)) Reply.ok() else Reply.error(711)
        "Seek" -> seek(call.arg("Unit"), call.arg("Target").orEmpty())
        "SetPlayMode" -> {
            val m = call.arg("NewPlayMode")
            if (m !in MODES) Reply.error(712) else { // Play mode not supported
                player.mode = m!!
                Reply.ok()
            }
        }
        "AddURIToQueue" -> enqueue(
            listOfNotNull(call.arg("EnqueuedURI")),
            listOf(call.arg("EnqueuedURIMetaData").orEmpty()),
            call,
        )
        "AddMultipleURIsToQueue" -> {
            val uris = call.arg("EnqueuedURIs").orEmpty().split(' ').filter { it.isNotEmpty() }
            enqueue(uris, Queue.metas(call.arg("EnqueuedURIsMetaData").orEmpty(), uris.size), call)
        }
        "RemoveAllTracksFromQueue" -> {
            player.clear()
            Reply.ok()
        }
        "RemoveTrackFromQueue" -> {
            val place = call.arg("ObjectID")?.removePrefix("Q:0/")?.toIntOrNull()
            val seen = call.arg("UpdateID")
            // In one turn, as the screen's own ⊖: from the queue the controller's page showed, or none is taken out
            val removed = place != null && player.inTurn { asSeen(seen, player.queueVersion) && player.remove(place) }
            if (removed) Reply.ok() else Reply.error(701) // No such object: not there, or not where the page had it
        }
        "GetTransportInfo" -> Reply.ok(
            "CurrentTransportState" to player.state.upnp,
            "CurrentTransportStatus" to if (player.failed) "ERROR_OCCURRED" else "OK",
            "CurrentSpeed" to "1",
        )
        "GetPositionInfo" -> {
            // A controller asks this every few seconds while it shows the room: what the output runs at is read
            // again for it, so a codec set to another rate meanwhile shows there, and here.
            player.reread()
            val f = player.playing
            Reply.ok(
                "Track" to player.track.toString(),
                "TrackDuration" to clock(player.lengthMs()),
                "TrackMetaData" to player.meta.ifEmpty { "NOT_IMPLEMENTED" },
                "TrackURI" to player.uri,
                "RelTime" to clock(player.positionMs),
                "AbsTime" to "NOT_IMPLEMENTED",
                "RelCount" to "2147483647",
                "AbsCount" to "2147483647",
                // SoPlay's own, for a controller that shows what the screen here does: the track's rate, the rate
                // its output runs at (0: Android doesn't tell), whether that is the direct output with the track on
                // it bit-perfect, how many times the output ran out of sound in this track, and the name Android has
                // for what it plays to ("" for the phone's own speaker).
                "X_SourceRate" to (f?.rate ?: 0).toString(),
                "X_OutputRate" to (f?.outputRate ?: 0).toString(),
                "X_OutputDirect" to if (f?.direct == true) "1" else "0",
                "X_Underruns" to player.underruns.toString(),
                "X_OutputName" to outputNameNow(),
            )
        }
        "GetMediaInfo" -> Reply.ok(
            "NrTracks" to player.tracks.toString(),
            "MediaDuration" to "NOT_IMPLEMENTED",
            "CurrentURI" to player.transport,
            "CurrentURIMetaData" to player.transportMeta,
            "NextURI" to "",
            "NextURIMetaData" to "",
            "PlayMedium" to "NETWORK",
            "RecordMedium" to "NOT_IMPLEMENTED",
            "WriteStatus" to "NOT_IMPLEMENTED",
        )
        "GetTransportSettings" -> Reply.ok("PlayMode" to player.mode, "RecQualityMode" to "NOT_IMPLEMENTED")
        // In a speaker's own names: a controller looks for X_DLNA_SeekTime before it offers to seek. With nothing to
        // play, as an empty queue, Set alone.
        "GetCurrentTransportActions" -> Reply.ok(
            "Actions" to buildString {
                append("Set")
                val plays = playable(player.uri) != null
                if (plays) append(", Stop, Pause, Play")
                // A stream without an end can't be sought in. Stopped, no length is known: a queue's track has one.
                val stopped = plays && player.state == PlayState.STOPPED && player.queued
                if (player.lengthMs() > 0 || stopped) append(", X_DLNA_SeekTime")
                if (player.has(1)) append(", Next")
                if (player.queued && player.tracks > 0) append(", Previous, X_DLNA_SeekTrackNr")
            },
        )
        else -> Reply.error(401)
    }

    /** To a time in the track, by a time from where it is, or to a track of the queue. */
    private fun seek(unit: String?, target: String): Reply = when (unit) {
        "TRACK_NR" -> if (player.jump(target.toIntOrNull() ?: 0)) Reply.ok() else Reply.error(711) // Illegal seek target
        "REL_TIME", "TIME_DELTA" -> {
            val by = millis(target.removePrefix("+").removePrefix("-"))
            // Stopped, the track isn't open and its length isn't known: any time is taken, for the next Play.
            val end = if (player.state == PlayState.STOPPED) Long.MAX_VALUE else player.lengthMs()
            val to = when {
                by == null -> null
                unit == "REL_TIME" -> by
                else -> (player.positionMs + if (target.startsWith("-")) -by else by).coerceIn(0, end)
            }
            when {
                to == null || end == 0L || to > end -> Reply.error(711)
                player.seek(to) -> Reply.ok()
                else -> Reply.error(701)
            }
        }
        else -> Reply.error(710) // Seek mode not supported
    }

    /**
     * Tracks into the queue: all of them or none, as one a file share's or a music service's can't play here. A file
     * of this device's own library is taken too: a controller hands back what it read from the queue.
     */
    private fun enqueue(uris: List<String>, metas: List<String>, call: Call): Reply {
        if (uris.isEmpty()) return Reply.error(402)
        if (uris.any { playable(it) == null } || !shared(uris)) return Reply.error(714)
        var at = call.arg("DesiredFirstTrackNumberEnqueued")?.toIntOrNull() ?: 0
        val next = call.arg("EnqueueAsNext") == "1"
        if (at == 0 && next && player.queued) at = player.track + 1
        val (first, total, version) = player.add(uris.mapIndexed { i, uri -> Item(uri, metas.getOrElse(i) { "" }) }, at, next)
        if (first == 0) return Reply.error(501) // More than the queue takes, or the room is going off: none went in
        return Reply.ok(
            "FirstTrackNumberEnqueued" to first.toString(),
            "NumTracksAdded" to uris.size.toString(),
            "NewQueueLength" to total.toString(),
            "NewUpdateID" to version.toString(),
        )
    }

    /**
     * The queue, read in pages, as a speaker lists its own: [PAGE] tracks at most, as a speaker gives, whatever was
     * asked (0 is all), so no one asking makes the whole of a large queue at once, and fewer where long descriptions
     * would make the answer too large (Queue.page); TotalMatches tells the rest.
     */
    private fun directory(call: Call): Reply {
        if (call.action != "Browse") return Reply.error(401)
        if (call.arg("ObjectID") != "Q:0" || call.arg("BrowseFlag") != "BrowseDirectChildren") return Reply.error(701)
        val asked = call.arg("RequestedCount")?.toIntOrNull() ?: 0
        val page = player.page(call.arg("StartingIndex")?.toIntOrNull() ?: 0, if (asked in 1..PAGE) asked else PAGE)
        return Reply.ok(
            "Result" to page.didl,
            "NumberReturned" to page.returned.toString(),
            "TotalMatches" to page.total.toString(),
            "UpdateID" to page.version.toString(),
        )
    }

    /** Volume is Android's media volume, 0 to 100 here: over Bluetooth the headphones apply it. */
    private fun rendering(call: Call): Reply {
        val max = audio.getStreamMaxVolume(stream)
        fun percent() = mediaVolume(audio)
        fun step(percent: Int) = (percent.coerceIn(0, 100) * max / 100f).roundToInt()
        return when (call.action) {
            "GetVolume" -> Reply.ok("CurrentVolume" to percent().toString())
            "SetVolume" -> {
                audio.setStreamVolume(stream, step(call.arg("DesiredVolume")?.toIntOrNull() ?: return Reply.error(402)), 0)
                Reply.ok()
            }
            "SetRelativeVolume" -> {
                // Android has fewer steps than 100: a change too small for one still moves one, in its direction.
                val by = (call.arg("Adjustment")?.toIntOrNull() ?: return Reply.error(402)).coerceIn(-100, 100)
                val now = audio.getStreamVolume(stream)
                val to = step(percent() + by).let { if (it == now) now + by.coerceIn(-1, 1) else it }
                audio.setStreamVolume(stream, to.coerceIn(0, max), 0)
                Reply.ok("NewVolume" to percent().toString())
            }
            "GetMute" -> Reply.ok("CurrentMute" to if (audio.isStreamMute(stream)) "1" else "0")
            "SetMute" -> {
                val on = call.arg("DesiredMute") ?: return Reply.error(402)
                audio.adjustStreamVolume(stream, if (on == "1") AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
                Reply.ok()
            }
            else -> Reply.error(401)
        }
    }

    companion object {
        const val DESCRIPTION = "/xml/device_description.xml"
        private val MODES = setOf("NORMAL", "REPEAT_ALL", "REPEAT_ONE", "SHUFFLE", "SHUFFLE_NOREPEAT", "SHUFFLE_REPEAT_ONE")
    }
}
