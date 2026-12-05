package nl.stouthart.soplay

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup

const val BOTH_DP = 431 // A screen this wide, three tiles across, has room for the level above and the mini player's skips
const val BRAND_DP = 597 // Where that is the app's name, from this width: four tiles across, a tablet upright

/**
 * The width of the level above where it and the page's own name, [above] and [name] wide, have [room] between them:
 * its own while both fit. When they don't, the shorter stays whole and the longer gets the rest; two long ones share
 * the room four to five, so a long name doesn't leave "Al…" of the level above.
 */
internal fun aboveShare(room: Int, above: Int, name: Int): Int {
    val share = room / 9 * 4
    return when {
        above + name <= room || above <= share -> above
        name <= room - share -> room - name
        else -> share
    }
}

/**
 * A head's trail: the level above, its ›, the page's own name and the count of what it lists, its four children in that
 * order, on one baseline; the first two gone on a screen too narrow for the level above ([BOTH_DP], [BRAND_DP]), the
 * count where the page counts none, which the page sees to. The count shows whole; both names do while they fit beside
 * it, and a name that doesn't ends in … ([aboveShare]).
 */
class Trail(context: Context, attrs: AttributeSet?) : ViewGroup(context, attrs) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val above = getChildAt(0)
        val sep = getChildAt(1)
        val name = getChildAt(2)
        val count = getChildAt(3)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        fun exactly(width: Int) = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
        val all = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(widthSpec)
        var countWidth = 0
        if (count.visibility != GONE) {
            count.measure(free, free)
            countWidth = count.measuredWidth
        }
        val room = maxOf(0, all - countWidth) // The names'
        name.measure(free, free)
        var nameWidth = minOf(name.measuredWidth, room)
        var aboveWidth = 0
        var sepWidth = 0
        if (above.visibility != GONE) {
            above.measure(free, free)
            sep.measure(free, free)
            sepWidth = sep.measuredWidth
            val names = maxOf(0, room - sepWidth)
            aboveWidth = aboveShare(names, above.measuredWidth, name.measuredWidth)
            nameWidth = minOf(name.measuredWidth, names - aboveWidth)
            above.measure(exactly(aboveWidth), free)
        }
        name.measure(exactly(nameWidth), free)
        setMeasuredDimension(
            resolveSize(aboveWidth + sepWidth + nameWidth + countWidth, widthSpec), resolveSize(name.measuredHeight, heightSpec),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val base = getChildAt(2).baseline
        var x = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            val from = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - x - v.measuredWidth else x
            val y = base - v.baseline // The count's letters are smaller: it starts lower
            v.layout(from, y, from + v.measuredWidth, y + v.measuredHeight)
            x += v.measuredWidth
        }
    }
}
