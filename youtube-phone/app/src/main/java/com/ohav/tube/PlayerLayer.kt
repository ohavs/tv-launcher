package com.ohav.tube

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The watch page, floating above the page being browsed as in the YouTube app: full size, or a small window that keeps
 * playing and can be dragged to any corner, resized (double tap or pinch) or pushed off a side. The page itself is never
 * resized for the small window or picture-in-picture, only drawn smaller and cut to the video, so the site does not
 * rearrange or stop its player.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class PlayerLayer(private val activity: Activity, private val listener: Listener) : FrameLayout(activity) {
    enum class Mode { HIDDEN, FULL, MINI, BARE }

    interface Listener {
        fun onModeChanged(mode: Mode)
        fun onToggle()
        /** Swiped up on the video: it should fill the screen. */
        fun onSwipeUp()
        /** The small window was pushed off the side (pause) or pulled back (play on, if it was playing). */
        fun onAside(aside: Boolean)
        fun onClose()
    }

    var mode = Mode.HIDDEN
        private set
    /** Height of the site's bottom bar, px: the small window stays above it. */
    var barHeight = 0
        set(value) {
            field = value
            if (mode == Mode.MINI && !holding) glide(home()) else draw()
        }

    private val density = resources.displayMetrics.density
    private val gap = dp(12).toFloat()
    private val topBar = dp(48).toFloat()
    private val page = FrameLayout(activity).apply {
        pivotX = 0f
        pivotY = 0f
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val r = view.clipBounds
                if (r == null || shrink == 0f) outline.setRect(0, 0, view.width, view.height)
                else outline.setRoundRect(r, dp(12) * shrink / view.scaleX)
            }
        }
    }
    private val cover = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.BLACK) }
    private val coverRest = Skeleton(activity)
    private val toggle = button(R.drawable.ic_pause, R.string.pause) { listener.onToggle() }
    private val close = button(R.drawable.ic_close, R.string.close) { listener.onClose() }
    private val progress = Progress(activity)
    /** What lies over the small window: pause and close in its top corners, the red line at its bottom. */
    private val controls = FrameLayout(activity).apply {
        addView(View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x99000000.toInt(), 0))
        }, LayoutParams(-1, dp(56)))
        addView(toggle, LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.START))
        addView(close, LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END))
        addView(progress, LayoutParams(-1, dp(3), Gravity.BOTTOM))
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, dp(12).toFloat())
        }
    }
    /** Left at the side when the small window is pushed off it. */
    private val handle = ImageView(activity).apply {
        setImageResource(R.drawable.ic_chevron)
        setBackgroundResource(R.drawable.handle)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = context.getString(R.string.show_player)
        setOnClickListener { setAside(false) }
    }

    private var web: View? = null
    private var before = Mode.HIDDEN
    /** Size of the page: this view's size, except in picture-in-picture, where it stays what it was. */
    private var pageWidth = 0
    private var pageHeight = 0
    /** The video in the page, px. */
    private val video = RectF()
    /** 0 = full size, 1 = small window. */
    private var shrink = 0f
        set(value) {
            field = value
            draw()
        }
    private val mover = ValueAnimator().apply {
        interpolator = DecelerateInterpolator()
        duration = 220
        addUpdateListener { shrink = it.animatedValue as Float }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                target?.let { target = null; set(it) }
            }
        })
    }
    private var target: Mode? = null

    /** Where the small window is now, and where it belongs. */
    private val mini = RectF()
    private var atRight = !rtl()
    private var atBottom = true
    private var large = false
    private var aside = false
    private val glider = ValueAnimator.ofFloat(0f, 1f).apply { interpolator = DecelerateInterpolator(1.6f); duration = 240 }

    init {
        visibility = GONE
        addView(page, LayoutParams(-1, -1))
        addView(controls, LayoutParams(0, 0))
        addView(handle, LayoutParams(dp(32), dp(64)))
        controls.visibility = GONE
        handle.visibility = GONE
        page.addView(coverRest, LayoutParams(-1, -1))
        page.addView(cover, LayoutParams(-1, 0))
    }

    fun attach(view: View) {
        web?.let(page::removeView)
        web = view
        page.addView(view, 0, LayoutParams(-1, -1))
    }

    /** Covers the page with the video's still until it has something to show. */
    fun showCover(image: Bitmap?) {
        val height = fullWidth() * 9 / 16
        cover.setImageBitmap(image)
        cover.layoutParams = cover.layoutParams.apply { this.height = height }
        coverRest.top = height.toFloat()
        cover.visibility = VISIBLE
        coverRest.visibility = VISIBLE
    }

    fun hideCover() {
        cover.visibility = GONE
        coverRest.visibility = GONE
        cover.setImageBitmap(null)
    }

    fun show(now: NowPlaying) {
        toggle.setImageResource(if (now.playing) R.drawable.ic_pause else R.drawable.ic_play)
        toggle.contentDescription = context.getString(if (now.playing) R.string.pause else R.string.play)
        progress.show(now)
        val box = now.box
        if (box.width() <= 0 || box.height() <= 0) return
        val old = RectF(video)
        video.set(box.left * density, box.top * density, box.right * density, box.bottom * density)
        if (mode == Mode.MINI && !holding && old != video) glide(home()) else draw()
    }

    fun expand() {
        if (aside) { aside = false; listener.onAside(false) }
        if (mode == Mode.HIDDEN) {
            set(Mode.FULL)
            translationY = parentHeight().toFloat()
            animate().translationY(0f).setDuration(220).start()
        } else if (mode == Mode.MINI) move(Mode.FULL)
    }

    fun minimize() {
        if (mode == Mode.FULL) move(Mode.MINI)
    }

    fun hide() {
        aside = false
        set(Mode.HIDDEN)
    }

    /** Picture-in-picture: the whole window is the video. */
    fun bare(on: Boolean) {
        if (on == (mode == Mode.BARE)) return
        if (on) { before = mode; set(Mode.BARE) } else set(before)
    }

    /** The page says this touch belongs to one of its own controls (the seek bar), so it can't drag the player down. */
    fun leaveTouchToPage() {
        if (!dragging) startedOnVideo = false
    }

    private fun move(to: Mode) {
        mover.cancel()
        glider.cancel()
        if (to == Mode.MINI) mini.set(home())
        target = to
        mover.setFloatValues(shrink, if (to == Mode.MINI) 1f else 0f)
        mover.start()
    }

    private fun set(next: Mode) {
        target = null
        mover.cancel()
        glider.cancel()
        animate().cancel()
        translationY = 0f
        mode = next
        holding = false
        visibility = if (next == Mode.HIDDEN) GONE else VISIBLE
        if (next == Mode.MINI) mini.set(home())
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
        page.measure(exactly(pageWidth), exactly(pageHeight))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        page.layout(0, 0, pageWidth, pageHeight)
        if (changed && mode == Mode.MINI && !holding) mini.set(home())
        draw()
    }

    private fun source() = if (video.isEmpty) RectF(0f, 0f, pageWidth.toFloat(), pageWidth * 9f / 16) else video

    /** The small window's resting place: its corner, or just past the side it was pushed off. */
    private fun home(): RectF {
        val v = source()
        val narrow = min(width, height).toFloat()
        val ratio = (v.width() / v.height()).coerceIn(0.5f, 2.4f)
        var w = if (large) narrow - 2 * gap else max(narrow * 0.5f, 196 * density)
        // Upright videos: as tall as the wide ones are wide, not taller.
        if (ratio < 1f) w *= if (large) 0.6f else 0.62f
        val h = w / ratio
        val x = when {
            aside -> if (atRight) width.toFloat() else -w
            atRight -> width - gap - w
            else -> gap
        }
        val y = if (atBottom) height - barHeight - gap - h else topBar + gap
        return RectF(x, y, x + w, y + h)
    }

    private fun glide(to: RectF) {
        val from = RectF(mini)
        glider.cancel()
        glider.removeAllUpdateListeners()
        glider.addUpdateListener {
            val t = it.animatedValue as Float
            fun mix(a: Float, b: Float) = a + (b - a) * t
            mini.set(mix(from.left, to.left), mix(from.top, to.top), mix(from.right, to.right), mix(from.bottom, to.bottom))
            draw()
        }
        glider.start()
    }

    private fun draw() {
        if (width == 0 || pageWidth == 0) return
        val v = source()
        val small = mode != Mode.BARE && shrink > 0f
        page.elevation = if (small) dp(8) * shrink else 0f
        if (mode == Mode.BARE) {
            setBackgroundColor(Color.BLACK)
            place(1f, v, RectF(0f, 0f, width.toFloat(), height.toFloat()))
        } else {
            background = null
            place(shrink, v, mini)
        }
        page.clipToOutline = small
        page.invalidateOutline()

        val over = mode != Mode.BARE && shrink == 1f
        controls.visibility = if (over) VISIBLE else GONE
        handle.visibility = if (over && aside) VISIBLE else GONE
        if (!over) return
        val w = mini.width().toInt()
        val h = mini.height().toInt()
        if (controls.width != w || controls.height != h) {
            controls.measure(exactly(w), exactly(h))
            controls.layout(0, 0, w, h)
        }
        controls.elevation = dp(8).toFloat()
        controls.translationX = mini.left
        controls.translationY = mini.top
        handle.elevation = dp(8).toFloat()
        handle.scaleX = if (atRight) 1f else -1f
        handle.translationX = if (atRight) (width - handle.width).toFloat() else 0f
        handle.translationY = mini.centerY() - handle.height / 2f
        // Placed by translation, so from the left edge also in right-to-left languages.
        handle.offsetLeftAndRight(-handle.left)
    }

    /** Draws the page between full size (0) and only its video [v], centred in [cell] (1). */
    private fun place(amount: Float, v: RectF, cell: RectF) {
        val fit = min(cell.width() / v.width(), cell.height() / v.height())
        val scale = 1f + (fit - 1f) * amount
        page.scaleX = scale
        page.scaleY = scale
        page.translationX = (cell.left + (cell.width() - v.width() * fit) / 2 - v.left * fit) * amount
        page.translationY = (cell.top + (cell.height() - v.height() * fit) / 2 - v.top * fit) * amount
        page.clipBounds = if (amount == 0f) null else Rect(
            mix(0, v.left.toInt(), amount), mix(0, v.top.toInt(), amount),
            mix(pageWidth, v.right.toInt(), amount), mix(pageHeight, v.bottom.toInt(), amount),
        )
    }

    private fun mix(a: Int, b: Int, amount: Float) = (a + (b - a) * amount).toInt()
    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
    private fun rtl() = resources.configuration.layoutDirection == LAYOUT_DIRECTION_RTL
    private fun parentHeight() = (parent as? View)?.height ?: resources.displayMetrics.heightPixels
    private fun fullWidth() = pageWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels

    // ---- gestures --------------------------------------------------------------------------------
    // Full: drag the video down to shrink it, swipe up to fill the screen. Small: tap to open, drag to a corner or off a side, double tap or pinch to resize.
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var startedOnVideo = false
    private var dragging = false
    private var swipingUp = false
    /** A finger has the small window. */
    private var holding = false
    private val grabbed = RectF()
    private var velocity: VelocityTracker? = null
    private val taps = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { if (mode == Mode.MINI) expand(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { resize(!large); return true }
    })
    private val pinch = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (abs(detector.scaleFactor - 1f) < 0.12f) return false
            resize(detector.scaleFactor > 1f)
            return true
        }
    })

    private fun resize(toLarge: Boolean) {
        if (mode != Mode.MINI || toLarge == large) return
        large = toLarge
        glide(home())
    }

    private fun setAside(on: Boolean) {
        if (aside != on) {
            aside = on
            listener.onAside(on)
        }
        glide(home())
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        // Around the small window, touches belong to the page being browsed.
        if (mode == Mode.MINI && e.actionMasked == MotionEvent.ACTION_DOWN) {
            val mine = if (aside) handle.hit(e) else mini.contains(e.x, e.y)
            if (!mine) return false
        }
        return super.dispatchTouchEvent(e)
    }

    private fun View.hit(e: MotionEvent) = e.x >= translationX && e.x < translationX + width && e.y >= translationY && e.y < translationY + height

    /** The page asks to keep every touch it handles; dragging the video down still belongs to the player. */
    override fun requestDisallowInterceptTouchEvent(disallow: Boolean) {
        if (!(mode == Mode.FULL && startedOnVideo)) super.requestDisallowInterceptTouchEvent(disallow)
    }

    private fun track(e: MotionEvent) {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = e.x
            downY = e.y
            velocity?.recycle()
            velocity = VelocityTracker.obtain()
        }
        velocity?.addMovement(e)
    }

    private fun speed(): Pair<Float, Float> {
        val v = velocity ?: return 0f to 0f
        v.computeCurrentVelocity(1000)
        val speed = v.xVelocity to v.yVelocity
        v.recycle()
        velocity = null
        return speed
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (mode == Mode.MINI) {
            if (aside) return false
            track(e)
            // The two buttons get their taps; everything else, and any drag, moves the window.
            val onButton = downY - mini.top < close.height && (downX - mini.left < toggle.width || mini.right - downX < close.width)
            if (e.actionMasked == MotionEvent.ACTION_DOWN && !onButton) return true
            return e.actionMasked == MotionEvent.ACTION_MOVE && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)
        }
        if (mode != Mode.FULL) return false
        track(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> startedOnVideo = e.y < if (video.isEmpty) width * 9f / 16 else video.bottom
            MotionEvent.ACTION_POINTER_DOWN -> startedOnVideo = false
            MotionEvent.ACTION_MOVE -> {
                val dy = e.y - downY
                // Any way that is more up than sideways: a thumb moves in an arc.
                if (startedOnVideo && -dy > slop * 1.5f && -dy > abs(e.x - downX)) {
                    swipingUp = true
                    return true
                }
                if (startedOnVideo && dy > slop * 1.5f && dy > abs(e.x - downX) * 1.5f) {
                    // A busy phone may deliver the whole drag as this one move, so it already counts.
                    dragging = true
                    mini.set(home())
                    follow(e)
                    return true
                }
            }
        }
        return false
    }

    private fun follow(e: MotionEvent) {
        shrink = ((e.y - downY) / max(mini.top, height * 0.45f)).coerceIn(0f, 1f)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (mode == Mode.MINI) return onMiniTouch(e)
        if (swipingUp) {
            velocity?.addMovement(e)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                swipingUp = false
                val (_, speed) = speed()
                // Short is enough, unless the finger went back down.
                if (e.actionMasked == MotionEvent.ACTION_UP && speed < dp(200) && (downY - e.y > dp(28) || speed < -dp(300))) listener.onSwipeUp()
            }
            return true
        }
        if (!dragging) return mode == Mode.FULL
        velocity?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> follow(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                val (_, speed) = speed()
                val down = e.actionMasked == MotionEvent.ACTION_UP && (speed > dp(600) || (speed > -dp(600) && shrink > 0.3f))
                move(if (down) Mode.MINI else Mode.FULL)
            }
        }
        return true
    }

    private fun onMiniTouch(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        taps.onTouchEvent(e)
        if (e.actionMasked != MotionEvent.ACTION_DOWN) velocity?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> if (holding) { holding = false; glide(home()) }
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount > 1 || pinch.isInProgress) return true
                val dx = e.x - downX
                val dy = e.y - downY
                if (!holding && (abs(dx) > slop || abs(dy) > slop)) {
                    holding = true
                    glider.cancel()
                    grabbed.set(mini)
                }
                if (holding) {
                    mini.set(grabbed)
                    mini.offset(dx, dy.coerceIn(-grabbed.top, max(0f, height - barHeight - grabbed.bottom + gap)))
                    draw()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (holding) {
                holding = false
                val (vx, vy) = speed()
                // Where it would come to rest if let go at this speed.
                val x = mini.centerX() + vx * 0.12f
                val y = mini.centerY() + vy * 0.12f
                atRight = x > width / 2f
                atBottom = y > (height - barHeight) / 2f
                val out = min(mini.width() * 0.2f, dp(64).toFloat())
                setAside(x < out - gap || x > width - out + gap)
            }
        }
        return true
    }

    private fun button(icon: Int, label: Int, onClick: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        contentDescription = context.getString(label)
        setBackgroundResource(R.drawable.ripple_round_light)
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * density).toInt()

    /** The red line along the bottom of the small window. Runs on by itself between the page's reports. */
    private class Progress(context: android.content.Context) : View(context) {
        private val paint = Paint()
        private var now: NowPlaying? = null
        private var at = 0L

        fun show(state: NowPlaying) {
            now = state
            at = SystemClock.elapsedRealtime()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val state = now ?: return
            if (state.durationMs <= 0) return
            val run = if (state.playing) ((SystemClock.elapsedRealtime() - at) * state.rate).toLong() else 0
            val part = ((state.positionMs + run).toFloat() / state.durationMs).coerceIn(0f, 1f)
            paint.color = 0x4DFFFFFF
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.color = context.getColor(R.color.red)
            canvas.drawRect(0f, 0f, width * part, height.toFloat(), paint)
            if (state.playing) postInvalidateDelayed(500)
        }
    }

    /** Grey shapes in place of the title, channel and buttons until the page is there. */
    private class Skeleton(context: android.content.Context) : View(context) {
        var top = 0f
            set(value) { field = value; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.mini) }

        init { setBackgroundColor(context.getColor(R.color.page)) }

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val w = width / d
            fun bar(left: Float, y: Float, right: Float, h: Float, r: Float = 4f) =
                canvas.drawRoundRect(left * d, top + y * d, right * d, top + (y + h) * d, r * d, r * d, paint)
            canvas.save()
            if (layoutDirection == LAYOUT_DIRECTION_RTL) canvas.scale(-1f, 1f, width / 2f, 0f)
            bar(12f, 16f, w * 0.85f, 18f)
            bar(12f, 44f, w * 0.5f, 12f)
            bar(12f, 72f, 48f, 36f, 18f)
            bar(60f, 72f, 150f, 36f, 18f)
            bar(12f, 128f, w - 12, 76f, 12f)
            bar(0f, 220f, w, w * 9 / 16, 0f)
            canvas.restore()
        }
    }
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
