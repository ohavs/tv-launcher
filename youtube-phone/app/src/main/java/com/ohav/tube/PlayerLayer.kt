package com.ohav.tube

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * The watch page, floating above the page being browsed as in the YouTube app: full size, or dragged down to a
 * mini player that keeps playing. It has its own WebView ([web]), so browsing never interrupts the video.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class PlayerLayer(activity: Activity, private val listener: Listener) : FrameLayout(activity) {
    enum class Mode { HIDDEN, FULL, MINI, BARE }

    interface Listener {
        fun onModeChanged(mode: Mode)
        fun onToggle()
        fun onClose()
    }

    var mode = Mode.HIDDEN
        private set
    /** Bottom of the video in the page, px: where a downward drag may start. */
    private var videoBottom = 0
    /** Height of the site's bottom bar, px: the mini player sits on top of it. */
    var barHeight = 0
        set(value) {
            field = value
            if (mode == Mode.MINI) place()
        }
    /** Tells the page to show nothing but the video. */
    var onBare: (Boolean) -> Unit = {}

    private val density = resources.displayMetrics.density
    private val miniHeight = dp(60)
    private val page = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) }
    private val cover = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.BLACK) }
    private val coverRest = View(activity).apply { setBackgroundColor(activity.getColor(R.color.page)) }
    private val title = TextView(activity).apply { textSize = 14f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(activity.getColor(R.color.text)) }
    private val channel = TextView(activity).apply { textSize = 12f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(activity.getColor(R.color.text_dim)) }
    private val toggle = button(R.drawable.ic_pause, R.string.pause) { listener.onToggle() }
    private val bar = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(activity.getColor(R.color.mini))
        elevation = 0f
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(channel)
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = miniHeight * 16 / 9 + dp(12); marginEnd = dp(4) })
        addView(toggle, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(button(R.drawable.ic_close, R.string.close) { listener.onClose() }, LinearLayout.LayoutParams(dp(48), dp(48)))
    }
    private var web: View? = null
    private var before = Mode.HIDDEN

    init {
        visibility = GONE
        isClickable = true
        addView(bar, LayoutParams(-1, -1))
        addView(page, LayoutParams(-1, -1))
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
        cover.setImageBitmap(image)
        cover.layoutParams = cover.layoutParams.apply { height = width() * 9 / 16 }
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
        if (now.bottom > 0) videoBottom = dp(now.bottom)
    }

    fun expand() {
        if (mode == Mode.FULL) return
        val from = if (mode == Mode.MINI) travel() else parentHeight().toFloat()
        set(Mode.FULL)
        translationY = from
        animate().translationY(0f).setDuration(220).withEndAction(null).start()
    }

    fun minimize() {
        if (mode != Mode.FULL) return
        animate().translationY(travel()).setDuration(200).withEndAction { set(Mode.MINI) }.start()
    }

    fun hide() = set(Mode.HIDDEN)

    /** Picture-in-picture: the whole window is the video. */
    fun bare(on: Boolean) {
        if (on == (mode == Mode.BARE)) return
        if (on) { before = mode; set(Mode.BARE) } else set(before)
    }

    private fun set(next: Mode) {
        animate().cancel()
        translationY = 0f
        mode = next
        place()
        listener.onModeChanged(next)
    }

    private fun place() {
        visibility = if (mode == Mode.HIDDEN) GONE else VISIBLE
        val mini = mode == Mode.MINI
        layoutParams = (layoutParams as LayoutParams).apply {
            height = if (mini) miniHeight else LayoutParams.MATCH_PARENT
            gravity = Gravity.BOTTOM
            bottomMargin = if (mini) barHeight else 0
        }
        page.layoutParams = (page.layoutParams as LayoutParams).apply {
            width = if (mini) miniHeight * 16 / 9 else LayoutParams.MATCH_PARENT
            gravity = Gravity.START
        }
        onBare(mini || mode == Mode.BARE)
    }

    private fun parentHeight() = (parent as? View)?.height ?: resources.displayMetrics.heightPixels
    private fun width() = (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
    private fun travel() = (parentHeight() - miniHeight - barHeight).toFloat()

    // ---- gestures: drag the video down to minimise; tap the mini player to open, fling it down to close ----
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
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

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (mode == Mode.MINI) {
            // Everything but the two buttons belongs to the mini player.
            val buttons = dp(96)
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            return if (rtl) e.x > buttons else e.x < width - buttons
        }
        if (mode != Mode.FULL) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; dragging = false; startedOnVideo = e.y.toInt() in 0 until (if (videoBottom > 0) videoBottom else width * 9 / 16) }
            MotionEvent.ACTION_POINTER_DOWN -> startedOnVideo = false
            MotionEvent.ACTION_MOVE -> {
                val dy = e.rawY - downY
                if (startedOnVideo && dy > slop * 1.5f && dy > abs(e.rawX - downX) * 1.5f) {
                    dragging = true
                    downY = e.rawY
                    velocity = VelocityTracker.obtain()
                    return true
                }
            }
        }
        return false
    }

    private var startedOnVideo = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (mode == Mode.MINI) return miniGestures.onTouchEvent(e)
        if (!dragging) return mode == Mode.FULL
        // The view itself moves, so measure in screen coordinates.
        val screen = MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY) }
        velocity?.addMovement(screen)
        screen.recycle()
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> translationY = (e.rawY - downY).coerceIn(0f, travel())
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                val speed = velocity?.run { computeCurrentVelocity(1000); yVelocity } ?: 0f
                velocity?.recycle()
                velocity = null
                val down = e.actionMasked == MotionEvent.ACTION_UP && (speed > dp(600) || (speed > -dp(600) && translationY > travel() * 0.3f))
                if (down) minimize() else animate().translationY(0f).setDuration(180).withEndAction(null).start()
            }
        }
        return true
    }

    private fun button(icon: Int, label: Int, onClick: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        imageTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.text))
        contentDescription = context.getString(label)
        background = null
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * density).toInt()
}
