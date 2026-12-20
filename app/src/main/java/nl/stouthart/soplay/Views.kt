package nl.stouthart.soplay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.roundToInt

/** Shown, or gone and taking no room. */
var View.shown: Boolean
    get() = visibility == View.VISIBLE
    set(v) {
        visibility = if (v) View.VISIBLE else View.GONE
    }

/** Rounds the view's corners by [dp], as a cover's and a card's are. */
fun View.rounded(dp: Int) {
    clipToOutline = true
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, dp * view.resources.displayMetrics.density)
    }
}

/**
 * A picture that is square: as wide as it is given room for, and as tall; or, where its height is given too, as large
 * as fits both, as Now Playing's cover.
 */
class Square(context: Context, attrs: AttributeSet?) : ImageView(context, attrs) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val wide = MeasureSpec.getSize(widthSpec)
        val tall = MeasureSpec.getSize(heightSpec)
        val side = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) wide else minOf(wide, tall)
        setMeasuredDimension(side, side)
    }
}

/**
 * What it holds, in the middle and no wider than its android:maxWidth, its own padding counted in: a list or a card
 * doesn't stretch across a tablet's screen.
 */
class Capped(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private val widestId: Int // Its resource, where it is one: it may be another once a tablet turns (now_wide)
    private var widest: Int
    private val start = paddingLeft
    private val end = paddingRight
    private var added = 0

    init {
        val a = context.obtainStyledAttributes(attrs, intArrayOf(android.R.attr.maxWidth))
        widestId = a.getResourceId(0, 0)
        widest = a.getDimensionPixelSize(0, Int.MAX_VALUE)
        a.recycle()
    }

    // The screen turned, and the page isn't made anew: the width is read again.
    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        if (widestId != 0) widest = resources.getDimensionPixelSize(widestId)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val extra = maxOf(0, (MeasureSpec.getSize(widthSpec) - widest) / 2)
        if (extra != added) {
            added = extra
            setPadding(start + extra, paddingTop, end + extra, paddingBottom)
        }
        super.onMeasure(widthSpec, heightSpec)
    }
}

/**
 * What lies behind frosted glass (Glass): the lists and tiles that scroll on under a page's head and under the mini
 * player. It draws what it holds through a drawing of its own, which the glass over it draws once more, blurred; what
 * changes in it, as a list that scrolls, shows in both without either being drawn anew.
 */
class Behind(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    val drawing = RenderNode("behind")

    override fun dispatchDraw(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated) return super.dispatchDraw(canvas)
        drawing.setPosition(0, 0, width, height)
        val into = drawing.beginRecording()
        try {
            super.dispatchDraw(into)
        } finally {
            drawing.endRecording()
        }
        canvas.drawRenderNode(drawing)
    }
}

private const val BLUR_DP = 34f // A blur of 20dp, as a web page counts one (its spread; this is the radius)
private const val SATURATE = 1.8f

/**
 * Frosted glass, as a page's head and the mini player are: what is [behind] it shows through blurred, its colors
 * stronger, under a wash of the page's ground; what it holds is drawn over that. Without something behind it, the
 * page's ground alone.
 */
class Glass(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val blurred = RenderNode("glass").apply {
        val radius = BLUR_DP * resources.displayMetrics.density
        val colors = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(SATURATE) })
        setRenderEffect(RenderEffect.createColorFilterEffect(colors, RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)))
    }
    private val here = IntArray(2)
    private val there = IntArray(2)

    /** What scrolls under this glass. */
    var behind: Behind? = null
        set(b) {
            field = b
            invalidate()
        }

    init {
        setWillNotDraw(false) // The glass itself, under what it holds
    }

    // A touch on the glass that none of its buttons takes is the glass's: not one for the row or the choice that
    // scrolled under it, which the page beneath would get otherwise.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = true

    override fun onDraw(canvas: Canvas) {
        val b = behind
        if (b == null || !canvas.isHardwareAccelerated) return canvas.drawColor(context.getColor(R.color.bg))
        getLocationInWindow(here)
        b.getLocationInWindow(there)
        blurred.setPosition(0, 0, width, height)
        val into = blurred.beginRecording()
        try {
            into.translate((there[0] - here[0]).toFloat(), (there[1] - here[1]).toFloat())
            into.drawRenderNode(b.drawing)
        } finally {
            blurred.endRecording()
        }
        canvas.drawColor(context.getColor(R.color.bg)) // Under the blur: where nothing lies behind, the page's ground
        canvas.drawRenderNode(blurred)
        canvas.drawColor(context.getColor(R.color.glass))
    }
}

private const val LEAST_COVER_DP = 160

/**
 * Now Playing's column: its first view, the cover, is a square as large as what the rest leaves room for, the column's
 * width at most, and the whole stands in the middle of the room, the cover right over the track's name.
 */
class Fit(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val cover = getChildAt(0).layoutParams
        cover.height = 0
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) // What the rest takes
        val wide = measuredWidth - paddingLeft - paddingRight
        val room = MeasureSpec.getSize(heightSpec) - measuredHeight
        cover.height = minOf(wide, maxOf(room, (LEAST_COVER_DP * resources.displayMetrics.density).toInt()))
        super.onMeasure(widthSpec, heightSpec)
    }
}

/** What Now Playing's seven controls draw side by side, with Quick skip's two, in dp. */
private const val SEVEN_DP = 196

/**
 * Now Playing's controls. With Quick skip's two there are seven: 32dp between them by what is drawn, as without those,
 * or what the row has room for, as on a phone; the boxes at its ends may then reach past it, by what they leave
 * undrawn. Set as the row is measured, so that its first frame has it.
 */
class Transport(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        if (findViewById<View>(R.id.skip_back).shown) space(MeasureSpec.getSize(widthSpec))
        super.onMeasure(widthSpec, heightSpec)
    }

    private fun space(width: Int) {
        val dp = resources.displayMetrics.density
        val gap = minOf(32f, (width / dp - SEVEN_DP) / 6)
        for (i in 1 until childCount) {
            val place = getChildAt(i).layoutParams as MarginLayoutParams
            // Less what a flat glyph's box leaves undrawn at a side: 13dp, and 12 for Repeat's, the last
            val undrawn = if (i == childCount - 1) 12 else 13
            place.marginStart = ((gap - undrawn) * dp).roundToInt()
            place.resolveLayoutDirection(layoutDirection) // Without it the margin counts from a later layout on
        }
    }
}
