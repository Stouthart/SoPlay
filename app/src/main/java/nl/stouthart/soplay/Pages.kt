package nl.stouthart.soplay

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Paint
import android.media.AudioManager
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import java.text.NumberFormat
import java.util.Locale

/** "44.1 kHz", "96 kHz": with a point whatever the device's language, as a rate is written everywhere. */
fun khz(hz: Int) = if (hz % 1000 == 0) "${hz / 1000} kHz" else "${hz / 1000.0} kHz"

/** 225000 as "3:45", and from an hour on as "1:02:03": plain digits in any language. */
fun time(ms: Long): String {
    val s = ms / 1000
    return if (s < 3600) String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60) else String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
}

/** The formats that hold the music as it was recorded: their names show in green. */
private val LOSSLESS = setOf("FLAC", "ALAC", "WAV", "PCM", "AIFF")

/** The formats that never do; M4A and Ogg files hold either kind. */
private val LOSSY = setOf("MP3", "AAC", "VORBIS", "OPUS")

/**
 * A file's format, worded as Deck does: "FLAC 44.1 kHz 16-bit"; with its bit rate and no depth for one that isn't
 * lossless, "MP3 320 kb/s 44.1 kHz". As far as Android's index tells it.
 */
internal fun quality(mime: String, rate: Int, bits: Int, kbps: Int): String {
    val codec = if (mime.startsWith("audio/")) codecName(mime) else "" // Not "*", as a stream's description may say
    val rated = kbps > 0 && codec !in LOSSLESS
    return listOf(
        codec,
        if (rated) "$kbps kb/s" else "",
        if (rate > 0) khz(rate) else "",
        if (bits > 0 && !rated && codec !in LOSSY) "$bits-bit" else "",
    ).filter { it.isNotEmpty() }.joinToString(" ")
}

/** A track's line under its name, as Deck's: its artist, its length and its format, as far as each is known. */
private fun line(artist: String, ms: Long, format: String) =
    listOf(artist, if (ms > 0) time(ms) else "", format).filter { it.isNotEmpty() }.joinToString(" · ")

/** The line of a library track. */
internal fun detail(t: Track) = line(t.artist, t.durationMs, quality(t.mime, t.rate, t.bits, (t.bitrate + 500) / 1000))

/** The line of a queued track; a service's stream format isn't known until it plays. */
internal fun detail(item: Item): String {
    val meta = item.meta
    val format = if (streamUrl(item.uri)?.let(::deckService) == true) "" else
        quality(didlMime(meta), didlRate(meta), didlBits(meta), didlKbps(meta))
    return line(didl(meta, "dc:creator").orEmpty(), didlDuration(meta), format)
}

/** The artist and the album a description names, as "Artist · Album"; "" where it names neither. */
fun by(meta: String) = listOfNotNull(didl(meta, "dc:creator"), didl(meta, "upnp:album")).joinToString(" · ")

/** The track's name: its title; a stream without one, its server's name, as the media controls show it. */
fun Player.title() = mediaTitle(meta, uri) ?: uri

fun Player.by() = by(meta)

/** A button that can be tapped, or one that is dimmed and can't: as Next at the queue's end. */
fun View.able(on: Boolean) {
    isEnabled = on
    alpha = if (on) 1f else 0.5f
}

/**
 * A page of the screen: its views, made once, and what it shows of the player and the library each time one of them
 * changes. [key] names it in the screen's saved state.
 */
abstract class Page(protected val a: MainActivity, layout: Int, val key: String) {
    val view: View = a.layoutInflater.inflate(layout, a.pages, false)
    private val feet = ArrayList<Pair<View, Int>>() // What scrolls here, each with the room under its last row
    private var fromLibrary = false // The level above is the app's name, whatever is under the page
    private var own: CharSequence = "" // The page's own name
    private var alone = false // The app's name alone in the head, in green: the library's tabs name it

    init {
        val head = view.findViewById<Glass>(R.id.head)
        val behind = view.findViewById<Behind>(R.id.behind)
        head.behind = behind // Its head is glass over the rest
        // TalkBack reads the head first, though it comes after the rest it's drawn over: not a whole list before it.
        // Both are marked, as a link between views TalkBack doesn't see is dropped.
        head.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        behind.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        head.accessibilityTraversalBefore = R.id.behind
    }

    /** The mini player shows over its foot. */
    open val docked get() = true

    /** [v] scrolls under the mini player: while that shows, it has as much more room under its last row. */
    protected fun scrolls(v: View) {
        feet.add(v to v.paddingBottom)
    }

    /** The mini player takes [dock] pixels of the page's foot; 0 without it. */
    fun foot(dock: Int) {
        for ((v, own) in feet) if (v.paddingBottom != own + dock) v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, own + dock)
    }

    /** What plays, the library or a setting changed. */
    open fun show() = Unit

    private var seen = a.app.library

    /** True once after each new read of the library: a list's rows are filled again then, for covers that changed. */
    protected fun readAnew(): Boolean {
        if (seen === a.app.library) return false
        seen = a.app.library
        return true
    }

    /** The time moved on. */
    open fun tick() = Unit

    protected fun <T : View> find(id: Int): T = view.findViewById(id)

    /** What a page opened over this one has as the level above in its head; null for none. */
    open val name: CharSequence? get() = null

    /** Whether the page shows what [library] has of it: not an album or a list that is another there, or gone. */
    open fun current(library: Library) = true

    /**
     * The page shows over one named [name]: that is the level above in its head, before its own name, and a tap on it
     * goes back there. Not on a screen too narrow for both ([BOTH_DP], a phone): the page's own name alone. Where the
     * level above is the app's name instead ([head]), that goes to the library, and on the first page, which is the
     * library, nowhere; it shows where it fits whole, else the page's own name alone, as Now Playing and Settings
     * have it. The library's head on a screen narrower than [BRAND_DP] has the app's name alone, in green: its tabs
     * name the page.
     */
    fun above(name: CharSequence?) {
        val level = if (fromLibrary) a.getString(R.string.app_name) else name
        val width = a.resources.configuration.screenWidthDp
        alone = key == "library" && width < BRAND_DP
        showHeading()
        val has = level != null && !alone && (fromLibrary || width >= BOTH_DP)
        (find<View>(R.id.heading).parent as Trail).whole = fromLibrary
        val goes = key != "library"
        find<TextView>(R.id.above).apply {
            shown = has
            text = level
            contentDescription = if (has && goes) a.getString(R.string.back_to, level) else null
            // The app's name goes where the icon goes, which TalkBack names so already: once is enough.
            importantForAccessibility = if (fromLibrary) View.IMPORTANT_FOR_ACCESSIBILITY_NO else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            if (goes) setOnClickListener { if (fromLibrary) a.home() else a.close() }
        }
        find<View>(R.id.sep).shown = has
    }

    /**
     * The page's head, as Deck's without its sidebar: the app's icon, a tap on which goes to the library, the level
     * above ([above]) and the page's [name]. There is no Back arrow: Android's own back goes back. With [fromLibrary],
     * the level above is the app's name, in green, as on the first page, Now Playing and Settings; else it is the page
     * under this one.
     */
    protected fun head(name: CharSequence, fromLibrary: Boolean = false) {
        this.fromLibrary = fromLibrary
        heading(name)
        if (fromLibrary) find<TextView>(R.id.above).setTextColor(a.getColor(R.color.success))
        find<View>(R.id.mark_icon).rounded(7)
        if (key == "library") return // The icon only marks it: it is the library
        find<View>(R.id.mark).apply {
            setBackgroundResource(R.drawable.flat)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = a.getString(R.string.back_to, a.getString(R.string.app_name))
            setOnClickListener { a.home() }
        }
    }

    /** The page's own name in its head. */
    protected fun heading(name: CharSequence) {
        own = name
        showHeading()
        view.accessibilityPaneTitle = name // TalkBack says it as the page comes
    }

    /** The page's own name in the head, or the app's name alone, in green ([above]). */
    private fun showHeading() {
        find<TextView>(R.id.heading).apply {
            text = if (alone) a.getString(R.string.app_name) else own
            setTextColor(a.getColor(if (alone) R.color.success else R.color.text))
        }
    }

    /**
     * The library's tabs under the head of a page opened from it, as Deck keeps its sources: the one the page was
     * reached through is marked, and a tap on any of them goes to that list. What scrolls here, [under], starts below
     * them.
     */
    protected fun tabs(under: View) {
        val kinds: Tabs = find(R.id.kind)
        (kinds.parent as View).shown = true
        kinds.choose(a.libraryKind)
        for (i in 0 until kinds.childCount) kinds.getChildAt(i).setOnClickListener { a.toLibrary(i) }
        val top = a.resources.getDimensionPixelSize(R.dimen.under_library_head)
        under.setPadding(under.paddingLeft, top, under.paddingRight, under.paddingBottom)
    }

    /** How many tracks the page lists, or albums, after its name in the head; nothing for none. */
    protected fun count(n: Int) {
        find<TextView>(R.id.count).apply {
            shown = n > 0
            text = NumberFormat.getIntegerInstance().format(n)
        }
    }

    /** The head of a page that closes, as Now Playing's: [head], and a ✕ at its end, back to the page before. */
    protected fun closing(name: CharSequence, fromLibrary: Boolean = false) {
        head(name, fromLibrary)
        find<View>(R.id.close).apply {
            shown = true
            setOnClickListener { a.close() }
        }
    }

    /**
     * The head's Play all, as Deck's, before the gear: [tracks] take the queue's place and play from the first one, or
     * with Shuffle on from any of them. Gone where there are none.
     */
    protected fun playAll(tracks: List<Track>) {
        find<View>(R.id.play_all).apply {
            shown = tracks.isNotEmpty()
            setOnClickListener {
                val list = tracks.take(Queue.MAX_KEPT) // As many as the queue takes
                a.player.playList(list, if (a.player.shuffle) (1..list.size).random() else 1)
            }
        }
    }

    /** The button at the head's end. */
    protected fun action(icon: Int, name: Int, then: () -> Unit) {
        find<ImageView>(R.id.action).apply {
            shown = true
            setImageResource(icon)
            contentDescription = a.getString(name)
            setOnClickListener { then() }
        }
    }
}

/** A row's views (row.xml). */
class Row(val view: View) {
    val art: ImageView = view.findViewById(R.id.art)
    val title: TextView = view.findViewById(R.id.title)
    private val meta: TextView = view.findViewById(R.id.meta)
    val remove: ImageView = view.findViewById(R.id.remove) // The queue's ⊖, gone elsewhere

    private val side = view.paddingLeft
    private val edge = view.paddingTop

    init {
        art.rounded(8)
    }

    /**
     * Its place in a list of [count] rows that scrolls as one card: the card's ground, with the card's corners and
     * 1dp more room at the card's top and foot, as a card's edge takes.
     */
    fun place(i: Int, count: Int) {
        val first = i == 0
        val last = i == count - 1
        view.setBackgroundResource(
            when {
                first && last -> R.drawable.list
                first -> R.drawable.list_first
                last -> R.drawable.list_last
                else -> R.drawable.list_mid
            },
        )
        val more = (view.resources.displayMetrics.density + 0.5f).toInt()
        view.setPadding(side, edge + if (first) more else 0, side, edge + if (last) more else 0)
    }

    /** The name and the line under it, which is gone where it is ""; [playing] in green. */
    fun text(name: CharSequence, under: String, playing: Boolean = false) {
        title.text = name
        playing(playing)
        meta.text = under
        meta.shown = under.isNotEmpty()
    }

    /** The track that plays has its name in green, and TalkBack says so. */
    fun playing(on: Boolean) {
        title.setTextColor(view.context.getColor(if (on) R.color.success else R.color.text))
        view.stateDescription = if (on) view.context.getString(R.string.now_playing) else null
    }
}

/** A list's rows, one card: [count] of them, each filled by [fill]. */
class Rows(private val a: MainActivity, private val count: () -> Int, private val fill: (Int, Row) -> Unit) : BaseAdapter() {
    override fun getCount() = count()

    override fun getItem(i: Int) = i

    override fun getItemId(i: Int) = i.toLong()

    override fun getView(i: Int, old: View?, parent: ViewGroup): View {
        val row = old?.tag as? Row ?: Row(a.layoutInflater.inflate(R.layout.row, parent, false)).also { it.view.tag = it }
        row.place(i, count())
        fill(i, row)
        return row.view
    }
}

/** Albums as tiles: the cover, the title, and under it what [under] says of the album. */
class Tiles(private val a: MainActivity, private val albums: List<Album>, private val under: (Album) -> String) : BaseAdapter() {
    private class Tile(view: View) {
        val art: ImageView = view.findViewById(R.id.art)
        val title: TextView = view.findViewById(R.id.title)
        val meta: TextView = view.findViewById(R.id.meta)
    }

    override fun getCount() = albums.size

    override fun getItem(i: Int) = albums[i]

    override fun getItemId(i: Int) = albums[i].id

    override fun getView(i: Int, old: View?, parent: ViewGroup): View {
        val view = old ?: a.layoutInflater.inflate(R.layout.tile, parent, false)
        val tile = view.tag as? Tile ?: Tile(view).also {
            view.tag = it
            it.art.rounded(12)
            // The text's room: two lines of title and the one under it, at the font size set; its 66dp at least.
            val room = it.title.parent as View
            val needs = 2 * it.title.lineHeight + (2 * a.resources.displayMetrics.density).toInt() + maxOf(it.meta.lineHeight, it.meta.minHeight)
            if (needs > room.layoutParams.height) room.layoutParams.height = needs
        }
        val album = albums[i]
        a.app.covers.show(tile.art, album)
        tile.title.text = album.title
        tile.meta.text = under(album)
        return view
    }
}

/** The grid of [albums], each opening its page. */
private fun GridView.fill(a: MainActivity, albums: List<Album>, under: (Album) -> String) {
    adapter = Tiles(a, albums, under)
    setOnItemClickListener { _, _, i, _ -> a.open(AlbumPage(a, albums[i])) }
}

/**
 * [tracks] as a list, as all songs, a genre's and a playlist's: each with its own file's cover, the one that plays with
 * its name in green. A tap plays that one, with the list in the queue's place.
 */
private fun ListView.fill(a: MainActivity, tracks: List<Track>): Rows {
    val rows = Rows(a, { tracks.size }) { i, row ->
        val t = tracks[i]
        row.art.shown = true
        a.app.covers.show(row.art, t.id)
        row.text(t.title, detail(t), playing = t.uri == a.player.uri)
    }
    adapter = rows
    setOnItemClickListener { _, _, i, _ ->
        // The queue takes so many: of more tracks than that, those from this one on
        val from = if (tracks.size <= Queue.MAX_KEPT) 0 else i
        a.player.playList(tracks.subList(from, minOf(tracks.size, from + Queue.MAX_KEPT)), i - from + 1)
    }
    return rows
}

/**
 * Follows the track that plays from list position [was] to [now] (-1: not in the list): brings [now]'s row into view,
 * the least way up or down, when [was]'s showed, in part, between the list's paddings (under the head, above the mini
 * player); a list scrolled away from it stays where it is. At once where animations are off.
 */
fun ListView.follow(was: Int, now: Int) {
    if (now !in 0 until count || now == was || !shows(was)) return
    if (ValueAnimator.areAnimatorsEnabled()) {
        smoothScrollToPosition(now) // Within the paddings, and not at all where the row shows whole
        return
    }
    val row = getChildAt(now - firstVisiblePosition)
    val top = listPaddingTop
    val bottom = height - listPaddingBottom
    if (row != null && row.top >= top && row.bottom <= bottom) return
    val offset = if (now < firstVisiblePosition || row != null && row.top < top) 0 else {
        // An off-screen track need not be as tall as the first child, which can be a disc heading.
        val rowHeight = row?.height ?: adapter.getView(now, null, this).let {
            it.measure(
                MeasureSpec.makeMeasureSpec(width - listPaddingLeft - listPaddingRight, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            it.measuredHeight
        }
        (bottom - top - rowHeight).coerceAtLeast(0)
    }
    setSelectionFromTop(now, offset)
}

/** Whether the row at [position] shows, in part at least, between the list's paddings. */
private fun ListView.shows(position: Int): Boolean {
    val row = if (position < 0) null else getChildAt(position - firstVisiblePosition)
    return row != null && row.bottom > listPaddingTop && row.top < height - listPaddingBottom
}

private fun Album.year() = if (year > 0) year.toString() else ""

/**
 * The library, the first page: all albums as tiles, or the artists, the genres, the songs or the playlists as a list, by
 * the choice above them, kept as it was left. A tap on a song plays it, with all songs in the queue's place ([fill]). In
 * its place while there is nothing to show: why, and the button that mends it.
 */
class LibraryPage(a: MainActivity) : Page(a, R.layout.page_library, "library") {
    private val prefs = a.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val kinds: Tabs = find(R.id.kind)
    private val bar = kinds.parent as View // The tabs' row, which scrolls sideways where it must
    private val tiles: GridView = find(R.id.tiles)
    private val rows: ListView = find(R.id.rows)
    private val list = rows.parent as View
    private val empty: View = find(R.id.empty)
    private val emptyText: TextView = find(R.id.empty_text)
    private val emptyAction: TextView = find(R.id.empty_action)
    var kind = prefs.getInt("kind", 0).coerceIn(0, 4) // 0 albums, 1 artists, 2 genres, 3 songs, 4 playlists
        private set
    private var filled: Library? = null // The library the lists show
    private var songs: Rows? = null // The songs' list, while it shows
    private var playing = "" // The track that has its name in green there

    init {
        head(name, fromLibrary = true)
        action(R.drawable.ic_settings, R.string.settings) { a.open(SettingsPage(a)) }
        scrolls(tiles)
        scrolls(rows)
        for (i in 0 until kinds.childCount) kinds.getChildAt(i).setOnClickListener {
            if (i == kinds.chosen) return@setOnClickListener
            choose(i)
            show()
        }
        kinds.choose(kind)
    }

    /** The list [to] from now on; one that shows already stays where it was scrolled to. */
    fun choose(to: Int) {
        if (to == kind) return
        kind = to
        prefs.edit().putInt("kind", to).apply()
        kinds.choose(to)
        heading(name)
        filled = null
    }

    /** The list that shows, the page's name: what an album, an artist, a genre or a playlist opened from it is under. */
    override val name: CharSequence get() = (kinds.getChildAt(kind) as TextView).text

    override fun show() {
        val folder = MusicFolder.get(a)
        val library = a.app.library?.takeIf { it.folder == folder } // Not another folder's, kept where a read failed
        when {
            !a.app.allowed -> none(a.getString(R.string.need_access), R.string.allow_access) { a.askMusic() }
            library == null && a.app.failed && !a.app.reading -> none(a.getString(R.string.no_index), R.string.try_again) {
                a.app.read()
                show()
            }
            library == null || a.app.reading -> none(a.getString(R.string.loading), 0) {}
            library.tracks == 0 -> none(a.getString(R.string.no_music, folder.name), R.string.choose_folder) { a.chooseFolder() }
            else -> lists(library)
        }
    }

    /** No library to show: [why], and a button named [action] (0: none) that does [then]. */
    private fun none(why: String, action: Int, then: () -> Unit) {
        filled = null
        songs = null
        count(0)
        playAll(emptyList())
        empty.shown = true
        bar.shown = action == 0 // While it loads the tabs stand already: the list comes under them
        tiles.shown = false
        list.shown = false
        emptyText.text = why
        emptyAction.shown = action != 0
        if (action != 0) emptyAction.setText(action)
        emptyAction.setOnClickListener { then() }
    }

    private fun lists(library: Library) {
        if (library === filled) { // As it stands, where it was scrolled to
            if (songs != null && a.player.uri != playing) {
                val was = playing
                playing = a.player.uri
                songs?.notifyDataSetChanged()
                rows.follow(library.songs.rowOf(was), library.songs.rowOf(playing))
            }
            return
        }
        // The list that showed already, read anew, as after any new file on the device: it stays where it was.
        val showing: AbsListView = if (kind == 0) tiles else rows
        val place = if (filled?.folder == library.folder) showing.onSaveInstanceState() else null
        filled = library
        fill(library)
        place?.let(showing::onRestoreInstanceState)
    }

    /** Puts [library]'s list of the kind chosen in its place, with what the head says of it. */
    private fun fill(library: Library) {
        songs = null
        count(
            when (kind) {
                0 -> library.albums.size
                1 -> library.artists.size
                2 -> library.genres.size
                3 -> library.songs.size
                else -> library.playlists.size
            },
        )
        playAll(if (kind == 3) library.songs else emptyList()) // The other lists hold no tracks
        val none = kind == 4 && library.playlists.isEmpty()
        empty.shown = none
        bar.shown = true
        tiles.shown = kind == 0
        list.shown = kind != 0 && !none
        if (none) { // Said in the list's place, with the tabs left to go back by
            emptyText.text = a.getString(R.string.no_playlists, library.folder.name)
            emptyAction.shown = false
            return
        }
        if (kind == 0) {
            tiles.fill(a, library.albums) { it.artist }
            return
        }
        if (kind == 3) {
            playing = a.player.uri
            songs = rows.fill(a, library.songs)
            return
        }
        // The artists, with how many albums each has, or the genres or the playlists, with how many tracks.
        val of = kind
        val names = when (of) {
            1 -> library.artists.map { it.name to it.albums.size }
            2 -> library.genres.map { it.name to it.tracks.size }
            else -> library.playlists.map { it.name to it.tracks.size }
        }
        val glyph = when (of) {
            1 -> R.drawable.glyph_person
            2 -> R.drawable.glyph_library
            else -> R.drawable.glyph_playlist
        }
        val counted = if (of == 1) R.plurals.album_count else R.plurals.track_count
        rows.adapter = Rows(a, { names.size }) { i, row ->
            row.art.shown = true
            row.art.tag = null
            row.art.setImageResource(glyph)
            val (name, n) = names[i]
            row.text(name, a.resources.getQuantityString(counted, n, n))
        }
        rows.setOnItemClickListener { _, _, i, _ ->
            a.open(
                when (of) {
                    1 -> AlbumsPage(a, library.artists[i])
                    2 -> GenrePage(a, library.genres[i])
                    else -> PlaylistPage(a, library.playlists[i])
                },
            )
        }
    }
}

/** The albums of one artist, with their years. */
class AlbumsPage(a: MainActivity, private val artist: Artist) : Page(a, R.layout.page_albums, "artist:${artist.name}") {
    private val tiles: GridView = find(R.id.tiles)

    override val name: CharSequence = artist.name

    override fun current(library: Library) = library.artists.firstOrNull { it.name == artist.name }?.same(artist) == true

    init {
        head(artist.name)
        count(artist.albums.size)
        action(R.drawable.ic_settings, R.string.settings) { a.open(SettingsPage(a)) }
        tiles.fill(a, artist.albums) { it.year() }
        scrolls(tiles)
        tabs(tiles)
    }

    override fun show() {
        if (readAnew()) tiles.invalidateViews()
    }
}

/** A genre's or a playlist's tracks, a list as all songs are ([fill]). */
abstract class TracksPage(a: MainActivity, key: String, title: String, private val tracks: List<Track>) :
    Page(a, R.layout.page_list, key) {
    private val rows: Rows
    private val list: ListView = find(R.id.rows)
    private var playing = a.player.uri // The track that has its name in green

    init {
        head(title)
        count(tracks.size)
        playAll(tracks)
        action(R.drawable.ic_settings, R.string.settings) { a.open(SettingsPage(a)) }
        scrolls(list)
        tabs(list)
        rows = list.fill(a, tracks)
    }

    override fun show() {
        if (!readAnew() && a.player.uri == playing) return
        val was = playing
        playing = a.player.uri
        rows.notifyDataSetChanged()
        if (playing != was) list.follow(tracks.rowOf(was), tracks.rowOf(playing))
    }
}

/** A genre's tracks, by title. */
class GenrePage(a: MainActivity, private val genre: Genre) : TracksPage(a, "genre:${genre.name}", genre.name, genre.tracks) {
    override fun current(library: Library) = library.genres.firstOrNull { it.name == genre.name }?.same(genre) == true
}

/** A playlist's tracks, in its file's order. */
class PlaylistPage(a: MainActivity, private val playlist: Playlist) :
    TracksPage(a, "playlist:${playlist.path}", playlist.name, playlist.tracks) {
    override fun current(library: Library) = library.playlists.firstOrNull { it.path == playlist.path }?.same(playlist) == true
}

/**
 * An album's tracks, each with its own file's cover and, where every one has a number, that before its name. A tap on
 * a track plays the album from that one: the album takes the queue's place. The track that plays has its name in
 * green. A list, so that of a folder with hundreds of tracks as one album only those in sight are made.
 */
class AlbumPage(a: MainActivity, private val album: Album) : Page(a, R.layout.page_list, "album:${album.id}") {
    // The list's lines: a track by its index among the album's, or the line over a disc's as less than nothing
    private val lines = ArrayList<Int>()
    private val numbered = album.tracks.all { it.number > 0 } // As Deck: all of them, or none
    private val list: ListView = find(R.id.rows)
    private var playing = a.player.uri // The track that has its name in green

    override fun current(library: Library) = library.albums.firstOrNull { it.id == album.id }?.same(album) == true

    private val rows = object : BaseAdapter() {
        override fun getCount() = lines.size

        override fun getItem(i: Int) = lines[i]

        override fun getItemId(i: Int) = i.toLong()

        override fun getViewTypeCount() = 2

        override fun getItemViewType(i: Int) = if (lines[i] < 0) 1 else 0

        override fun areAllItemsEnabled() = false

        override fun isEnabled(i: Int) = lines[i] >= 0

        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val line = lines[i]
            if (line < 0) return disc(-line, i, old, parent)
            val row = old?.tag as? Row ?: Row(a.layoutInflater.inflate(R.layout.row, parent, false)).also { it.view.tag = it }
            row.place(i, lines.size)
            val t = album.tracks[line]
            row.art.shown = true
            a.app.covers.show(row.art, t.id)
            row.text(if (numbered) numbered(t) else t.title, detail(t), playing = t.uri == a.player.uri)
            return row.view
        }
    }

    init {
        head(album.title)
        count(album.tracks.size)
        playAll(album.tracks)
        action(R.drawable.ic_settings, R.string.settings) { a.open(SettingsPage(a)) }
        var disc = album.tracks[0].disc - 1
        for ((i, t) in album.tracks.withIndex()) {
            if (album.discs && t.disc != disc) { // A set of discs: each under its own line
                disc = t.disc
                lines.add(-maxOf(1, disc))
            }
            lines.add(i)
        }
        scrolls(list)
        tabs(list)
        list.adapter = rows
        list.setOnItemClickListener { _, _, i, _ -> a.player.playList(album.tracks, lines[i] + 1) }
    }

    /** The line over disc [number]'s tracks, in place [i] of the card: its top, where it is the first line. */
    private fun disc(number: Int, i: Int, old: View?, parent: ViewGroup): View {
        val line = (old ?: a.layoutInflater.inflate(R.layout.disc, parent, false)) as TextView
        line.text = a.getString(R.string.disc, number)
        line.setBackgroundResource(if (i == 0) R.drawable.list_first else R.drawable.list_mid)
        val more = if (i == 0) (a.resources.displayMetrics.density + 0.5f).toInt() else 0 // As Row.place
        line.setPadding(line.paddingLeft, line.paddingBottom + more, line.paddingRight, line.paddingBottom)
        return line
    }

    /** [t]'s name after its number, which is smaller and gray, also while the name is green, as Deck's. */
    private fun numbered(t: Track): CharSequence {
        val line = SpannableStringBuilder(t.number.toString())
        for (span in listOf(RelativeSizeSpan(13f / 15), ForegroundColorSpan(a.getColor(R.color.text2)))) {
            line.setSpan(span, 0, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return line.append(' ').append(t.title)
    }

    override fun show() {
        if (!readAnew() && a.player.uri == playing) return
        val was = playing
        playing = a.player.uri
        rows.notifyDataSetChanged()
        if (playing != was) list.follow(line(was), line(playing))
    }

    /** The list's line of the album's track at [uri]; -1 for none of them. */
    private fun line(uri: String) = album.tracks.rowOf(uri).let { if (it < 0) -1 else lines.indexOf(it) }
}

/**
 * Now Playing: the cover, the track, its format and what the output does with it, the time bar, which seeks, and the
 * controls. The queue is behind the button at its head, before the ✕.
 */
class NowPage(a: MainActivity) : Page(a, R.layout.page_now, "now") {
    private val art: ImageView = find(R.id.now_art)
    private val title: TextView = find(R.id.now_title)
    private val by: TextView = find(R.id.now_by)
    private val format: TextView = find(R.id.now_format)
    private val output: TextView = find(R.id.now_output)
    private val seek: SeekBar = find(R.id.seek)
    private val times: View = find(R.id.times)
    private val at: TextView = find(R.id.now_at)
    private val length: TextView = find(R.id.now_length)
    private val shuffle: ImageView = find(R.id.shuffle)
    private val previous: ImageView = find(R.id.previous)
    private val play: ImageView = find(R.id.play)
    private val next: ImageView = find(R.id.next)
    private val repeat: ImageView = find(R.id.repeat)
    private val skipBack: View = find(R.id.skip_back)
    private val skipOn: View = find(R.id.skip_on)
    private val step = QuickSkip.get(a) // Quick skip's seconds; 0 without its buttons
    private var held = false // The time bar's knob is under a finger: it stays where that puts it

    override val docked get() = false

    override val name: CharSequence get() = a.getString(R.string.now_playing) // The level above the queue

    init {
        closing(name, fromLibrary = true)
        action(R.drawable.ic_queue, R.string.queue) { a.open(QueuedPage(a)) }
        art.rounded(12)
        val p = a.player
        play.setOnClickListener { a.toggle() }
        previous.setOnClickListener { a.step(-1) }
        next.setOnClickListener { a.step(1) }
        if (step > 0) {
            quick(skipBack, R.id.skip_back_s, R.plurals.seconds_back, -step)
            quick(skipOn, R.id.skip_on_s, R.plurals.seconds_forward, step)
        }
        // In their turn, as every command: each reads how it stands and sets what follows from that.
        shuffle.setOnClickListener { p.soon { p.mode = playMode(!p.shuffle, p.repeat) } }
        repeat.setOnClickListener {
            p.soon {
                p.mode = playMode(
                    p.shuffle,
                    when (p.repeat) {
                        "" -> "all"
                        "all" -> "one"
                        else -> ""
                    },
                )
            }
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, to: Int, user: Boolean) {
                if (!user) return
                at.text = time(to.toLong())
                if (!held) p.soon { p.seek(to.toLong()) } // By a key: there at once
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                held = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                held = false
                val to = bar.progress.toLong()
                p.soon { p.seek(to) }
            }
        })
        seek.accessibilityDelegate = object : View.AccessibilityDelegate() { // The times, as Deck's, not a percentage
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.stateDescription = a.getString(R.string.position_of, at.text, length.text)
            }
        }
    }

    /** The media volume changed, or the device the music plays to: the output's line says it anew. */
    fun volume() = output(a.player)

    /** One of Quick skip's buttons: [seconds] on from where the track is, or back when negative. */
    private fun quick(button: View, number: Int, name: Int, seconds: Int) {
        button.shown = true
        button.contentDescription = a.resources.getQuantityString(name, step, step)
        find<TextView>(number).text = String.format(Locale.ROOT, "%d", step) // Plain digits in any language
        // Back stops at the start, on at the end, which goes on to the next track. Taps in quick succession add up,
        // each from where the last left it.
        button.setOnClickListener { a.player.quickSkip(seconds) }
    }

    override fun show() {
        val p = a.player
        if (p.uri.isEmpty()) { // Nothing left to show, as with the queue cleared from a controller
            view.post { a.close(this) }
            return
        }
        title.text = p.title()
        val names = p.by()
        by.text = names
        by.shown = names.isNotEmpty()
        val picture = p.art
        if (picture != null) art.setImageBitmap(picture) else art.setImageResource(R.drawable.cover_none)
        val playing = p.state == PlayState.PLAYING || p.state == PlayState.LOADING
        play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        play.contentDescription = a.getString(if (playing) R.string.pause else R.string.play)
        previous.able(p.hasPrevious())
        next.able(p.has(1))
        val on = ColorStateList.valueOf(a.getColor(R.color.accent_text))
        shuffle.imageTintList = if (p.shuffle) on else null
        shuffle.stateDescription = a.getString(if (p.shuffle) R.string.on else R.string.off)
        val again = p.repeat
        repeat.setImageResource(if (again == "one") R.drawable.ic_repeat_one else R.drawable.ic_repeat)
        repeat.imageTintList = if (again.isNotEmpty()) on else null
        repeat.stateDescription = a.getString(
            when (again) {
                "all" -> R.string.repeat_all
                "one" -> R.string.repeat_one
                else -> R.string.off
            },
        )
        format(p)
        output(p)
        val ms = p.lengthMs()
        skipBack.able(ms > 0) // Nothing to skip in, as with a stream
        skipOn.able(ms > 0)
        // Their room stays when there is no length, as for a stream or a track that failed: the line above the controls
        // then keeps the gap it has over a bar, and the controls stay where they stand for the next track.
        seek.visibility = if (ms > 0) View.VISIBLE else View.INVISIBLE
        times.visibility = seek.visibility
        if (ms > 0) {
            seek.max = ms.toInt()
            length.text = time(ms)
        }
    }

    override fun tick() {
        if (held || !seek.shown) return
        val ms = a.player.positionMs
        seek.progress = ms.toInt()
        at.text = time(ms)
    }

    /**
     * "FLAC 44.1 kHz 16-bit", in green for a lossless format; "MP3 320 kb/s 44.1 kHz" for one that isn't, where the
     * track's description tells its bit rate: a depth there is only what the decoder puts out. Or that the track
     * loads, or couldn't be played, and why where the error told.
     */
    private fun format(p: Player) {
        val f = p.playing
        val failure = p.failure
        format.shown = true
        if (format.maxLines != if (failure != null) 2 else 1) format.maxLines = if (failure != null) 2 else 1 // Its why whole
        when {
            failure != null -> {
                format.text = failure.say(a)
                format.setTextColor(a.getColor(R.color.warning))
            }
            f != null -> {
                val lossless = f.codec in LOSSLESS
                val kbps = if (lossless) 0 else didlKbps(p.meta)
                format.text = when {
                    lossless -> a.getString(R.string.format, f.codec, khz(f.rate), f.bits)
                    kbps > 0 -> a.getString(R.string.format_rated, f.codec, kbps, khz(f.rate))
                    else -> a.getString(R.string.format_unrated, f.codec, khz(f.rate)) // Its depth is only the decoder's
                }
                format.setTextColor(a.getColor(if (lossless) R.color.success else R.color.text2))
            }
            p.state == PlayState.LOADING -> {
                format.text = a.getString(R.string.loading)
                format.setTextColor(a.getColor(R.color.text2))
            }
            else -> format.shown = false
        }
    }

    /**
     * What the output runs at, the direct one named: green at the track's own rate, in the warning color when
     * Android's mixer resamples. Then Android's media volume, and in the warning color the times it ran out of
     * sound. The output's name comes last, so a long name doesn't hide the warning.
     */
    private fun output(p: Player) {
        val f = p.playing
        val dry = p.underruns
        output.visibility = when {
            f != null && (f.outputRate != 0 || dry > 0) -> View.VISIBLE
            p.state == PlayState.LOADING -> View.INVISIBLE // Its room stays, so the controls do, for the next track's
            else -> View.GONE
        }
        if (f == null || !output.shown) return
        val line = SpannableStringBuilder()
        var device: String? = null
        if (f.outputRate != 0) {
            line.append(a.getString(if (f.direct) R.string.direct_at else R.string.output_at, khz(f.outputRate)))
            val rated = a.getColor(if (f.outputRate == f.rate) R.color.success else R.color.warning) // Green: not resampled
            line.setSpan(ForegroundColorSpan(rated), 0, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val audio = a.getSystemService(AudioManager::class.java)
            line.append(" · ").append(a.getString(R.string.volume, mediaVolume(audio)))
            device = outputName(audio)
        }
        if (dry > 0) {
            val from = line.length
            if (line.isNotEmpty()) line.append(" · ")
            line.append(a.resources.getQuantityString(R.plurals.underruns, dry, dry))
            line.setSpan(ForegroundColorSpan(a.getColor(R.color.warning)), from, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        device?.let { line.append(" · ").append(it) }
        output.text = line
    }
}

/**
 * The queue: its tracks in their places, the one that plays in green, and their count after the head's name. A tap on a
 * track plays it, with the queue on from there; its ⊖ takes it out. Clear at its head empties the queue, asked first.
 */
class QueuedPage(a: MainActivity) : Page(a, R.layout.page_list, "queue") {
    private val list: ListView = find(R.id.rows)
    private val clear: View = find(R.id.clear)
    private val empty: View = find(R.id.empty)
    private var tracks: List<Item> = emptyList()
    private var version = -1 // The queue's, as the list shows it; none yet
    private var at = 0 // The place of the track that plays; 0 while the queue isn't what plays
    private var placed = false // The list has been put at the track that plays, once
    private val rows = Rows(a, { tracks.size }) { i, row ->
        val item = tracks[i]
        row.art.shown = true
        // A library track's cover is its own file's; another track's, as one a controller queued, the one its
        // description points to, as Now Playing shows; the note where it points to none.
        val id = trackId(item.uri)
        val address = if (id == null) didlCover(item.meta) else null
        when {
            id != null -> a.app.covers.show(row.art, id)
            address != null -> a.app.covers.show(row.art, address)
            else -> {
                row.art.tag = null
                row.art.setImageResource(R.drawable.cover_none)
            }
        }
        val title = didl(item.meta, "dc:title") ?: item.uri
        row.text(title, detail(item), playing = i + 1 == at)
        row.remove.shown = true
        row.remove.contentDescription = a.getString(R.string.remove_from_queue, title)
        row.remove.setOnClickListener { remove(i + 1) }
    }

    init {
        closing(a.getString(R.string.queue))
        clear.setOnClickListener { a.askClear() }
        scrolls(list)
        list.adapter = rows
        val p = a.player
        list.setOnItemClickListener { _, _, i, _ ->
            val seen = version
            p.soon {
                if (p.queueVersion != seen) return@soon
                if (!p.queued) p.set(p.queueUri, "") // Something else was set to play, as a station: the queue again
                if (p.jump(i + 1)) p.play()
            }
        }
    }

    /** Takes the track in [place] out, unless the queue changed since the list showed it: another may be there by then. */
    private fun remove(place: Int) {
        val seen = version
        val p = a.player
        p.soon { if (p.queueVersion == seen) p.remove(place) }
    }

    override fun show() {
        val p = a.player
        val v = p.queueVersion
        val now = if (p.queued) p.track else 0
        if (readAnew() || v != version || now != at) {
            val was = at
            val previous = tracks.getOrNull(was - 1)
            if (v != version) {
                tracks = p.queueTracks
                count(tracks.size)
                clear.shown = tracks.isNotEmpty()
                empty.shown = tracks.isEmpty()
            }
            version = v
            at = now
            list.shown = tracks.isNotEmpty()
            rows.notifyDataSetChanged()
            if (placed && previous != null && previous !== tracks.getOrNull(at - 1)) list.follow(was - 1, at - 1)
        }
        if (!placed && tracks.isNotEmpty()) {
            placed = true
            list.setSelection(maxOf(0, at - 2)) // With a track above it, where there is one
        }
    }
}

/**
 * Settings: the folder the library is read from, the Sonos room, and the app's own. Each choice counts at once.
 */
class SettingsPage(a: MainActivity) : Page(a, R.layout.page_settings, "settings") {
    private val folder: TextView = find(R.id.folder)
    private val found: TextView = find(R.id.found)
    private val rescan: TextView = find(R.id.rescan)
    private val address: TextView = find(R.id.address)
    private val room: Choices = find(R.id.room)
    private val state: TextView = find(R.id.state)

    init {
        closing(a.getString(R.string.settings), fromLibrary = true)
        scrolls(find(R.id.scroll))
        find<TextView>(R.id.name).text = deviceName(a)
        find<TextView>(R.id.copyright).text = a.getString(R.string.copyright, BuildConfig.VERSION_NAME)
        find<View>(R.id.choose).setOnClickListener { a.chooseFolder() }
        rescan.setOnClickListener { a.app.rescan() }
        // Off, On: the room is there for controllers, or gone, at once. On may first ask for the local network, and
        // asks again for a room that is on without it.
        room.getChildAt(0).setOnClickListener { if (room.chosen != 0) a.room(false) }
        room.getChildAt(1).setOnClickListener { if (room.chosen != 1 || !a.app.networkAllowed) a.roomOn() }
        // How much of a track on the network is fetched ahead of what plays: a new choice counts from the next track on.
        numbers(R.id.read_ahead, ReadAhead) { if (it < 1024) a.getString(R.string.kb, it) else a.getString(R.string.mb, it / 1024) }
        // How much silence the output plays before the sound where its device has to lock onto the stream (Resync delay):
        // from the next start on.
        numbers(R.id.resync_delay, ResyncDelay) { a.getString(R.string.ms, it) }
        mediaControls()
        // Off, or how far Now Playing's two skip buttons go: from its next opening on.
        numbers(R.id.quick_skip, QuickSkip) { if (it == 0) a.getString(R.string.off) else a.getString(R.string.seconds, it) }
        appearance()
    }

    override fun show() {
        val chosen = MusicFolder.get(a)
        folder.text = chosen.name
        val library = a.app.library?.takeIf { it.folder == chosen }
        val scanning = a.app.scanning
        val reading = a.app.reading // Another folder was chosen
        found.shown = library != null || scanning || reading
        if (scanning || reading) {
            found.setText(if (scanning) R.string.scanning else R.string.loading)
        } else if (library != null) {
            val res = a.resources
            found.text = a.getString(
                R.string.found,
                res.getQuantityString(R.plurals.track_count, library.tracks, library.tracks),
                res.getQuantityString(R.plurals.album_count, library.albums.size, library.albums.size),
            )
        }
        rescan.able(a.app.allowed && !scanning)
        address.text = a.address() ?: a.getString(R.string.no_network)
        val on = Room.get(a)
        val want = if (on) 1 else 0
        if (room.chosen != want) room.choose(want, slide = room.chosen >= 0) // Also as it comes on behind Android's question
        val service = a.app.service
        when {
            (a.refused || on) && !a.app.networkAllowed ->
                state(R.drawable.ic_warning, R.color.warning, a.getString(R.string.no_local_network))
            !on || service == null -> state.shown = false
            service.portTaken -> state(R.drawable.ic_warning, R.color.warning, a.getString(R.string.port_taken, PORT))
            else -> state(R.drawable.ic_check, R.color.success, a.getString(R.string.ready))
        }
    }

    private fun state(icon: Int, color: Int, text: CharSequence) {
        val c = a.getColor(color)
        state.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        state.compoundDrawableTintList = ColorStateList.valueOf(c)
        state.setTextColor(c)
        state.text = text
        state.shown = true
    }

    /** The row [id] of [setting]'s choices, each named by [name]: one chosen is kept at once. */
    private fun numbers(id: Int, setting: Numbers, name: (Int) -> String) {
        val row: Choices = find(id)
        for ((i, n) in setting.choices.withIndex()) {
            val v = row.getChildAt(i) as TextView
            v.text = name(n)
            v.setOnClickListener {
                if (i == row.chosen) return@setOnClickListener
                setting.set(a, n)
                row.choose(i, slide = true)
            }
        }
        row.choose(setting.choices.indexOf(setting.get(a)))
        fit(row)
    }

    /** Off, On: Android's media controls for what plays, there or gone at once. */
    private fun mediaControls() {
        val row: Choices = find(R.id.media_controls)
        for (i in 0 until row.childCount) row.getChildAt(i).setOnClickListener {
            if (i == row.chosen) return@setOnClickListener
            MediaControls.set(a, i == 1)
            row.choose(i, slide = true)
            a.app.service?.update()
        }
        row.choose(if (MediaControls.get(a)) 1 else 0)
        fit(row)
    }

    /** System, Light, Dark: Android recreates the screen in the new mode, on this page. */
    private fun appearance() {
        val row: Choices = find(R.id.appearance)
        val choices = Array(row.childCount) { row.getChildAt(it) as TextView }
        row.choose(Appearance.get(a))
        for ((i, v) in choices.withIndex()) v.setOnClickListener {
            if (i == row.chosen) return@setOnClickListener
            // The pill slides first: a new mode has Android rebuild the screen, which would cut the slide short.
            row.choose(i, slide = true) { Appearance.set(a, i) }
        }
        fit(row)
    }

    /** A row's labels at one size: the largest, from 14 sp down to 11, at which the longest fits its share of the row,
     * as a large font size would cut them short (past 11 sp, an ellipsis does). */
    private fun fit(row: Choices) {
        val choices = Array(row.childCount) { row.getChildAt(it) as TextView }
        choices[0].addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l == or - ol) return@addOnLayoutChangeListener // Only on a new width.
            val t = v as TextView
            val room = t.width - t.paddingLeft - t.paddingRight
            val paint = Paint(t.paint)
            var sp = 14f
            while (sp > 11f) {
                paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, a.resources.displayMetrics)
                if (choices.all { paint.measureText(it.text.toString()) <= room }) break
                sp -= 0.5f
            }
            t.post { for (c in choices) c.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp) } // Not inside the layout pass.
        }
    }
}
