package nl.stouthart.soplay

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup

const val BOTH_DP = 431 // A screen this wide has room for the level above: three tiles across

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
 * A head's trail: the level above, its › and the page's own name, its three children in that order; the first two
 * gone on a page without a level above, and on a screen too narrow for both (a phone, upright), which the page sees
 * to. Both names show whole while they fit; a name that doesn't ends in … ([aboveShare]).
 */
class Trail(context: Context, attrs: AttributeSet?) : ViewGroup(context, attrs) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val above = getChildAt(0)
        val sep = getChildAt(1)
        val name = getChildAt(2)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        fun exactly(width: Int) = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
        val room = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(widthSpec)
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
            resolveSize(aboveWidth + sepWidth + nameWidth, widthSpec), resolveSize(name.measuredHeight, heightSpec),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        var x = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            val from = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - x - v.measuredWidth else x
            v.layout(from, 0, from + v.measuredWidth, v.measuredHeight)
            x += v.measuredWidth
        }
    }
}
