package nl.stouthart.soplay

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

private const val LINE_DP = 3

/**
 * The library's choices under a page's head, as Deck's sources without its sidebar: tabs, each as wide as its name,
 * the chosen one marked by a line under it, not by a heavier name, which would move its neighbors. The tabs are its
 * children. It sits in a [HorizontalScrollView]: where the screen has no room for them all, the row scrolls sideways,
 * with the chosen one brought to its middle, as far as the row's ends allow.
 */
class Tabs(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val line = context.getDrawable(R.drawable.tab_line)!!
    private val thick = (LINE_DP * resources.displayMetrics.density).toInt()

    /** The chosen one's place, from 0; -1 for none yet. */
    var chosen = -1
        private set

    init {
        orientation = HORIZONTAL
        setWillNotDraw(false) // The chosen one's line
    }

    /** Marks tab [to]. */
    fun choose(to: Int) {
        for (i in 0 until childCount) getChildAt(i).isSelected = i == to // TalkBack says "Selected" on the chosen one.
        chosen = to
        if (isLaidOut) center()
        invalidate()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (changed) post { center() } // Once the row that holds it is laid out too
    }

    private fun center() {
        val row = parent as HorizontalScrollView
        val v = getChildAt(chosen) ?: return
        row.scrollTo(left + v.left + v.width / 2 - row.width / 2, 0) // The row stops it at its ends
    }

    override fun onDraw(canvas: Canvas) {
        val v = getChildAt(chosen) ?: return
        line.setBounds(v.left + v.paddingLeft, height - thick, v.right - v.paddingRight, height) // As wide as the name
        line.draw(canvas)
    }
}
