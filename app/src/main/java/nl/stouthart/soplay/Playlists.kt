package nl.stouthart.soplay

import org.w3c.dom.Element
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.InvalidPathException
import java.util.TreeMap
import javax.xml.parsers.DocumentBuilderFactory

private const val MAX_PLAYLIST_BYTES = 4 * 1024 * 1024 // Tens of thousands of lines
private val PLS_FILE = Regex("File(\\d+)=(.+)")

/**
 * What the playlist file named [name] lists, as it writes each, in its order, with / between folders. The kinds Android
 * reads, each read as it does: M3U (.m3u, .m3u8), PLS, WPL and XSPF; nothing for another name. A file over 4 MiB is
 * not read: it throws.
 */
internal fun entries(name: String, input: InputStream): List<String> {
    fun bytes(): ByteArray {
        val all = input.readNBytes(MAX_PLAYLIST_BYTES + 1)
        if (all.size > MAX_PLAYLIST_BYTES) throw IOException("playlist over 4 MiB")
        return all
    }
    fun lines() = bytes().toString(Charsets.UTF_8).removePrefix("\uFEFF").lines()
    // Android's own parser reads a DOCTYPE without following it: an entity, external or not, stays a reference node with
    // no text (the playlist is then skipped as unreadable), so no file is read and nothing grows. Checked on a phone; the
    // hardening a desktop JVM takes (a parser feature) throws there, and would leave every WPL and XSPF unread.
    fun elements(tag: String): List<Element> {
        val found = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(bytes().inputStream()).getElementsByTagName(tag)
        return List(found.length) { found.item(it) as Element }
    }
    val listed = when (name.substringAfterLast('.', "").lowercase()) {
        "m3u", "m3u8" -> lines().filterNot { it.startsWith("#") }
        // Numbered lines, as File1=…, in the order of their numbers
        "pls" -> lines().mapNotNull { PLS_FILE.matchEntire(it) }
            .mapNotNull { m -> m.groupValues[1].toIntOrNull()?.let { it to m.groupValues[2] } }
            .toMap(TreeMap()).values.toList()
        "wpl" -> elements("media").map { it.getAttribute("src") }
        "xspf" -> elements("location").map { it.textContent }
        else -> emptyList()
    }
    return listed.filter { it.isNotEmpty() }.map { it.replace('\\', '/') }
}

/** The library's tracks by where their files are, for the playlists that list them. */
internal class TrackFiles(files: List<Pair<String, Track>>) {
    private val paths = TreeMap<String, Track>(String.CASE_INSENSITIVE_ORDER) // The device's storage knows no case
    private val names = TreeMap<String, Track?>(String.CASE_INSENSITIVE_ORDER) // null for a name that two have

    init {
        for ((path, track) in files) {
            paths[path] = track
            val name = path.substringAfterLast('/')
            names[name] = if (name in names) null else track
        }
    }

    /**
     * The tracks a playlist in the folder [dir] lists as [entries], in that order. Matched as Android does: by the
     * path, from that folder on or from the top, else by the file's name where one track alone has it. An entry that
     * matches none is left out.
     */
    fun listed(entries: List<String>, dir: String): List<Track> {
        val from = File(dir).toPath()
        return entries.mapNotNull {
            val path = try {
                from.resolve(it).normalize().toString()
            } catch (_: InvalidPathException) { // As with a NUL in it: a line that matches nothing
                return@mapNotNull null
            }
            paths[path] ?: names[path.substringAfterLast('/')]
        }
    }
}
