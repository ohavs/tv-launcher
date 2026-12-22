package com.ohav.tube

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min

/**
 * The watch page, floating above the page being browsed as in the YouTube app: full size, or dragged down to a
 * mini player that keeps playing. The page itself is never resized for the mini player or picture-in-picture, only
 * drawn smaller and cut to the video, so the site does not rearrange or stop its player.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class PlayerLayer(private val activity: Activity, private val listener: Listener) : FrameLayout(activity) {
    enum class Mode { HIDDEN, FULL, MINI, BARE }

    interface Listener {
        fun onModeChanged(mode: Mode)
        fun onToggle()
        fun onClose()
    }

    var mode = Mode.HIDDEN
        private set
    /** Height of the site's bottom bar, px: the mini player sits on top of it. */
    var barHeight = 0
        set(value) {
            field = value
            draw()
        }

    private val density = resources.displayMetrics.density
    private val miniHeight = dp(60)
    private val cellWidth = miniHeight * 16 / 9
    private val panel = View(activity).apply { setBackgroundColor(activity.getColor(R.color.mini)) }
    private val page = FrameLayout(activity).apply { pivotX = 0f; pivotY = 0f }
    private val cover = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.BLACK) }
    private val coverRest = View(activity).apply { setBackgroundColor(activity.getColor(R.color.page)) }
    private val title = label(14f, R.color.text)
    private val channel = label(12f, R.color.text_dim)
    private val toggle = button(R.drawable.ic_pause, R.string.pause) { listener.onToggle() }
    private val bar = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(channel)
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = cellWidth + dp(12); marginEnd = dp(4) })
        addView(toggle, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(button(R.drawable.ic_close, R.string.close) { listener.onClose() }, LinearLayout.LayoutParams(dp(48), dp(48)))
    }
    private var web: View? = null
    private var before = Mode.HIDDEN
    /** Size of the page: this view's size, except in picture-in-picture, where it stays what it was. */
    private var pageWidth = 0
    private var pageHeight = 0
    /** The video in the page, px. */
    private val video = RectF()
    /** 0 = full size, 1 = mini player. */
    private var shrink = 0f
        set(value) {
            field = value
            draw()
        }
    private val mover = android.animation.ValueAnimator().apply {
        interpolator = DecelerateInterpolator()
        addUpdateListener { shrink = it.animatedValue as Float }
    }
    private var target: Mode? = null

    init {
        visibility = GONE
        addView(panel, LayoutParams(-1, -1))
        addView(bar, LayoutParams(-1, miniHeight))
        addView(page, LayoutParams(-1, -1))
        page.addView(coverRest, LayoutParams(-1, -1))
        page.addView(cover, LayoutParams(-1, 0))
        mover.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                target?.let { target = null; set(it) }
            }
        })
    }

    fun attach(view: View) {
        web?.let(page::removeView)
        web = view
        page.addView(view, 0, LayoutParams(-1, -1))
    }

    /** Covers the page with the video's still until it has something to show. */
    fun showCover(image: Bitmap?) {
        cover.setImageBitmap(image)
        cover.layoutParams = cover.layoutParams.apply { height = fullWidth() * 9 / 16 }
        cover.visibility = VISIBLE
        coverRest.visibility = VISIBLE
    }

    fun hideCover() {
        cover.visibility = GONE
        coverRest.visibility = GONE
        cover.setImageBitmap(null)
    }

    fun show(now: NowPlaying) {
        if (title.text != now.title) title.text = now.title
        if (channel.text != now.channel) channel.text = now.channel
        toggle.setImageResource(if (now.playing) R.drawable.ic_pause else R.drawable.ic_play)
        toggle.contentDescription = context.getString(if (now.playing) R.string.pause else R.string.play)
        val box = now.box
        if (box.width() > 0 && box.height() > 0) {
            video.set(box.left * density, box.top * density, box.right * density, box.bottom * density)
            draw()
        }
    }

    fun expand() {
        if (mode == Mode.HIDDEN) {
            set(Mode.FULL)
            translationY = parentHeight().toFloat()
            animate().translationY(0f).setDuration(220).start()
        } else if (mode == Mode.MINI) move(Mode.FULL)
    }

    fun minimize() {
        if (mode == Mode.FULL) move(Mode.MINI)
    }

    fun hide() = set(Mode.HIDDEN)

    /** Picture-in-picture: the whole window is the video. */
    fun bare(on: Boolean) {
        if (on == (mode == Mode.BARE)) return
        if (on) { before = mode; set(Mode.BARE) } else set(before)
    }

    private fun move(to: Mode) {
        mover.cancel()
        target = to
        mover.setFloatValues(shrink, if (to == Mode.MINI) 1f else 0f)
        mover.duration = 220
        mover.start()
    }

    private fun set(next: Mode) {
        target = null
        mover.cancel()
        animate().cancel()
        translationY = 0f
        mode = next
        visibility = if (next == Mode.HIDDEN) GONE else VISIBLE
        if (next == Mode.FULL) shrink = 0f else if (next == Mode.MINI) shrink = 1f else draw()
        listener.onModeChanged(next)
    }

    // ---- drawing ---------------------------------------------------------------------------------

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (pageWidth == 0 || !activity.isInPictureInPictureMode) {
            pageWidth = measuredWidth
            pageHeight = measuredHeight
        }
        page.measure(MeasureSpec.makeMeasureSpec(pageWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(pageHeight, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        page.layout(0, 0, pageWidth, pageHeight)
        draw()
    }

    private fun stripTop() = height - barHeight - miniHeight

    private fun draw() {
        if (width == 0 || pageWidth == 0) return
        val v = if (video.isEmpty) RectF(0f, 0f, pageWidth.toFloat(), pageWidth * 9f / 16) else video
        if (mode == Mode.BARE) {
            bar.visibility = GONE
            panel.setBackgroundColor(Color.BLACK)
            panel.clipBounds = null
            place(1f, v, 0f, 0f, width.toFloat(), height.toFloat())
            return
        }
        panel.setBackgroundColor(context.getColor(R.color.mini))
        panel.clipBounds = Rect(0, mix(0, stripTop(), shrink), width, mix(height, stripTop() + miniHeight, shrink))
        bar.visibility = if (shrink > 0f) VISIBLE else GONE
        bar.translationY = stripTop().toFloat()
        bar.alpha = ((shrink - 0.6f) / 0.4f).coerceIn(0f, 1f)
        place(shrink, v, if (layoutDirection == LAYOUT_DIRECTION_RTL) (width - cellWidth).toFloat() else 0f, stripTop().toFloat(), cellWidth.toFloat(), miniHeight.toFloat())
    }

    /** Draws the page between full size (0) and only its video [v], centred in the given cell (1). */
    private fun place(amount: Float, v: RectF, x: Float, y: Float, w: Float, h: Float) {
        val fit = min(w / v.width(), h / v.height())
        val scale = 1f + (fit - 1f) * amount
        page.scaleX = scale
        page.scaleY = scale
        page.translationX = (x + (w - v.width() * fit) / 2 - v.left * fit) * amount
        page.translationY = (y + (h - v.height() * fit) / 2 - v.top * fit) * amount
        page.clipBounds = if (amount == 0f) null else Rect(
            mix(0, v.left.toInt(), amount), mix(0, v.top.toInt(), amount),
            mix(pageWidth, v.right.toInt(), amount), mix(pageHeight, v.bottom.toInt(), amount),
        )
    }

    private fun mix(a: Int, b: Int, amount: Float) = (a + (b - a) * amount).toInt()
    private fun parentHeight() = (parent as? View)?.height ?: resources.displayMetrics.heightPixels
    private fun fullWidth() = pageWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels

    // ---- gestures: drag the video down to minimise; tap the mini player to open, fling it down to close ----
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var startedOnVideo = false
    private var dragging = false
    private var velocity: VelocityTracker? = null
    private val miniGestures = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean { expand(); return true }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (abs(vy) < abs(vx)) return false
            if (vy > 0) listener.onClose() else expand()
            return true
        }
    })

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        // Around the mini player, touches belong to the page being browsed.
        if (mode == Mode.MINI && e.actionMasked == MotionEvent.ACTION_DOWN && e.y.toInt() !in stripTop()..stripTop() + miniHeight) return false
        return super.dispatchTouchEvent(e)
    }

    /** The page asks to keep every touch it handles; dragging the video down still belongs to the player. */
    override fun requestDisallowInterceptTouchEvent(disallow: Boolean) {
        if (!(mode == Mode.FULL && startedOnVideo)) super.requestDisallowInterceptTouchEvent(disallow)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (mode == Mode.MINI) {
            // Everything but the two buttons belongs to the mini player.
            return if (layoutDirection == LAYOUT_DIRECTION_RTL) e.x > dp(96) else e.x < width - dp(96)
        }
        if (mode != Mode.FULL) return false
        if (e.actionMasked != MotionEvent.ACTION_DOWN) velocity?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                velocity?.recycle()
                velocity = VelocityTracker.obtain().apply { addMovement(e) }
                startedOnVideo = e.y < if (video.isEmpty) width * 9f / 16 else video.bottom
            }
            MotionEvent.ACTION_POINTER_DOWN -> startedOnVideo = false
            MotionEvent.ACTION_MOVE -> {
                val dy = e.y - downY
                if (startedOnVideo && dy > slop * 1.5f && dy > abs(e.x - downX) * 1.5f) {
                    // A busy phone may deliver the whole drag as this one move, so it already counts.
                    dragging = true
                    follow(e)
                    return true
                }
            }
        }
        return false
    }

    private fun follow(e: MotionEvent) {
        shrink = ((e.y - downY) / stripTop()).coerceIn(0f, 1f)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (mode == Mode.MINI) return miniGestures.onTouchEvent(e)
        if (!dragging) return mode == Mode.FULL
        velocity?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> follow(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                val speed = velocity?.run { computeCurrentVelocity(1000); yVelocity } ?: 0f
                velocity?.recycle()
                velocity = null
                val down = e.actionMasked == MotionEvent.ACTION_UP && (speed > dp(600) || (speed > -dp(600) && shrink > 0.3f))
                move(if (down) Mode.MINI else Mode.FULL)
            }
        }
        return true
    }

    private fun label(size: Float, color: Int) = TextView(context).apply {
        textSize = size
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(context.getColor(color))
    }

    private fun button(icon: Int, label: Int, onClick: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(context.getColor(R.color.text))
        contentDescription = context.getString(label)
        background = null
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * density).toInt()
}

/** Holds the page's fullscreen view; in picture-in-picture it keeps its size and is only drawn smaller. */
@SuppressLint("ViewConstructor")
class FullscreenFrame(private val activity: Activity, view: View) : FrameLayout(activity) {
    private val content = view

    init {
        setBackgroundColor(Color.BLACK)
        view.pivotX = 0f
        view.pivotY = 0f
        addView(view, LayoutParams(-1, -1))
    }

    private var w = 0
    private var h = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (w == 0 || !activity.isInPictureInPictureMode) { w = measuredWidth; h = measuredHeight }
        content.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        content.layout(0, 0, w, h)
        val scale = if (w == 0 || h == 0) 1f else min(width.toFloat() / w, height.toFloat() / h)
        content.scaleX = scale
        content.scaleY = scale
        content.translationX = (width - w * scale) / 2
        content.translationY = (height - h * scale) / 2
    }
}
