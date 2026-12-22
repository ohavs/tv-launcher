package com.ohav.tube

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlin.math.abs
import kotlin.math.min

// The YouTube app's building blocks: rows, pills, bottom sheets, snackbars. All of them made for a finger (48 dp and up).

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun Context.label(text: CharSequence?, size: Float, color: Int = R.color.text, bold: Boolean = false) = TextView(this).apply {
    this.text = text
    textSize = size
    setTextColor(getColor(color))
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
}

/** The rounded button of the app; [filled] is the one that stands out. */
fun Context.pill(text: Int, filled: Boolean, onClick: () -> Unit) = label(getString(text), 14f, if (filled) R.color.page else R.color.text, bold = true).apply {
    gravity = Gravity.CENTER
    textAlignment = View.TEXT_ALIGNMENT_GRAVITY
    minHeight = dp(48)
    setPadding(dp(20), 0, dp(20), 0)
    val shape = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(getColor(if (filled) R.color.text else R.color.chip)) }
    background = RippleDrawable(ColorStateList.valueOf(getColor(if (filled) R.color.ripple_inverse else R.color.ripple)), shape, null)
    setOnClickListener { onClick() }
}

/** A settings row: icon, title, a line of explanation, and room for a control at the end. The whole row is the button. */
@SuppressLint("ViewConstructor")
class Row(context: Context, icon: Int, title: CharSequence, summary: CharSequence? = null, end: View? = null, onClick: () -> Unit) : LinearLayout(context) {
    private val second = context.label(summary, 14f, R.color.text_dim).apply { visibility = if (summary == null) GONE else VISIBLE }

    var summary: CharSequence?
        get() = second.text
        set(value) {
            second.text = value
            second.visibility = if (value.isNullOrEmpty()) GONE else VISIBLE
        }

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(56)
        setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
        setBackgroundResource(R.drawable.ripple_row)
        addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(context.getColor(R.color.text))
        }, LayoutParams(context.dp(24), context.dp(24)).apply { marginEnd = context.dp(24) })
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(context.label(title, 16f))
            addView(second)
        }, LayoutParams(0, -2, 1f))
        if (end != null) addView(end, LayoutParams(-2, -2).apply { marginStart = context.dp(16) })
        setOnClickListener { onClick() }
    }
}

/** A row with a switch at its end: the row is the button, the switch only shows the state. */
@Suppress("UseSwitchCompatOrMaterialCode")
fun Context.switchRow(icon: Int, title: Int, summary: Int?, on: Boolean, onChange: (Boolean) -> Unit): Row {
    val switch = Switch(this).apply {
        isChecked = on
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    lateinit var row: Row
    fun tell() { if (Build.VERSION.SDK_INT >= 30) row.stateDescription = getString(if (switch.isChecked) R.string.on else R.string.off) }
    row = Row(this, icon, getString(title), summary?.let(::getString), switch) {
        switch.isChecked = !switch.isChecked
        tell()
        onChange(switch.isChecked)
    }
    tell()
    return row
}

/** A panel that slides up from the bottom, as the app's menus do. Dragging it down or tapping beside it closes it. */
class Sheet(activity: ComponentActivity, title: CharSequence?) : Dialog(activity, R.style.Sheet) {
    val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private var scroller: View? = null

    /** For content taller than the screen. */
    fun scrolling(list: View) {
        val view = ScrollView(context).apply { addView(list); isVerticalScrollBarEnabled = false }
        scroller = view
        content.addView(view)
    }

    init {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = GradientDrawable().apply { cornerRadius = activity.dp(12).toFloat(); setColor(activity.getColor(R.color.sheet)) }
            clipToOutline = true
            addView(View(activity).apply {
                background = GradientDrawable().apply { cornerRadius = activity.dp(2).toFloat(); setColor(activity.getColor(R.color.line)) }
            }, LinearLayout.LayoutParams(activity.dp(40), activity.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = activity.dp(8); bottomMargin = activity.dp(8) })
            if (title != null) addView(activity.label(title, 18f, bold = true).apply {
                setPadding(activity.dp(16), activity.dp(8), activity.dp(16), activity.dp(8))
                ViewCompat.setAccessibilityHeading(this, true)
            })
            addView(content)
        }
        val space = DragDown(activity, card, { scroller }) { dismiss() }
        space.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        space.setOnClickListener { cancel() }
        setContentView(space, ViewGroup.LayoutParams(-1, -1))
        // The screen is re-created when dark mode or the language changes; the panel goes with it.
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = dismiss()
        })
        window?.let {
            it.setLayout(-1, -1)
            WindowCompat.setDecorFitsSystemWindows(it, false)
        }
        ViewCompat.setOnApplyWindowInsetsListener(space) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val gap = activity.dp(8)
            v.setPadding(bars.left + gap, bars.top + gap, bars.right + gap, bars.bottom + gap)
            insets
        }
    }

    @SuppressLint("ViewConstructor")
    private class DragDown(context: Context, private val card: View, private val scroller: () -> View?, private val close: () -> Unit) : FrameLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downY = 0f
        private var held = false

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { downY = e.y; held = false }
            if (e.actionMasked == MotionEvent.ACTION_MOVE && downY >= card.top && e.y - downY > slop && scroller()?.canScrollVertically(-1) != true) held = true
            return held
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!held) return super.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> card.translationY = (e.y - downY).coerceAtLeast(0f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    held = false
                    if (e.actionMasked == MotionEvent.ACTION_UP && card.translationY > card.height * 0.3f) close()
                    else card.animate().translationY(0f).setDuration(160).start()
                }
            }
            return true
        }
    }

    companion object {
        /** One of a few options, with a tick beside the current one. */
        fun choose(activity: ComponentActivity, title: Int, options: List<Int>, current: Int, onPick: (Int) -> Unit) {
            val sheet = Sheet(activity, activity.getString(title))
            options.forEachIndexed { i, option ->
                sheet.content.addView(Row(activity, if (i == current) R.drawable.ic_check else R.drawable.ic_blank, activity.getString(option)) {
                    onPick(i)
                    sheet.dismiss()
                }.apply { isSelected = i == current })
            }
            sheet.content.setPadding(0, 0, 0, activity.dp(8))
            sheet.show()
        }
    }
}

/** A short notice at the bottom of the screen, with one thing to do about it. */
object Snack {
    fun show(root: FrameLayout, bottom: Int, text: Int, action: Int? = null, onAction: () -> Unit = {}) {
        val context = root.context
        root.findViewWithTag<View>(this)?.let(root::removeView)
        val view = LinearLayout(context).apply {
            tag = this@Snack
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            elevation = context.dp(10).toFloat()
            background = GradientDrawable().apply { cornerRadius = context.dp(8).toFloat(); setColor(context.getColor(R.color.text)) }
            minimumHeight = context.dp(48)
            setPadding(context.dp(16), 0, context.dp(4), 0)
            addView(context.label(context.getString(text), 14f, R.color.page), LinearLayout.LayoutParams(0, -2, 1f))
        }
        fun close() = view.animate().alpha(0f).setDuration(150).withEndAction { root.removeView(view) }.start()
        if (action != null) view.addView(context.label(context.getString(action), 14f, R.color.accent_inverse, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = context.dp(48)
            setPadding(context.dp(12), 0, context.dp(12), 0)
            setBackgroundResource(R.drawable.ripple_row)
            setOnClickListener { onAction(); close() }
        })
        root.addView(view, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(context.dp(12), 0, context.dp(12), bottom + context.dp(12))
        })
        view.alpha = 0f
        view.translationY = context.dp(16).toFloat()
        view.animate().alpha(1f).translationY(0f).setDuration(180).start()
        view.postDelayed({ if (view.parent != null) close() }, 5000)
    }
}

/** Pull to refresh that leaves sideways swipes (chips, shelves, Shorts) to the page. */
class PullLayout(private val activity: Activity) : SwipeRefreshLayout(activity) {
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop

    /** Where the page shows a Short, in px. Picture-in-picture shows only that: the page keeps its size and is drawn smaller. */
    val video = RectF()
    private var pageWidth = 0
    private var pageHeight = 0
    private fun page() = (0 until childCount).map(::getChildAt).firstOrNull { it is WebView }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (pageWidth == 0 || !activity.isInPictureInPictureMode) {
            pageWidth = measuredWidth
            pageHeight = measuredHeight
        } else page()?.measure(MeasureSpec.makeMeasureSpec(pageWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(pageHeight, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val page = page() ?: return
        val small = activity.isInPictureInPictureMode && !video.isEmpty
        if (small) page.layout(0, 0, pageWidth, pageHeight)
        val scale = if (small) min(width / video.width(), height / video.height()) else 1f
        page.pivotX = 0f
        page.pivotY = 0f
        page.scaleX = scale
        page.scaleY = scale
        page.translationX = if (small) (width - video.width() * scale) / 2 - video.left * scale else 0f
        page.translationY = if (small) (height - video.height() * scale) / 2 - video.top * scale else 0f
    }

    private var downX = 0f
    private var downY = 0f
    private var sideways = false

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; sideways = false }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(e.x - downX)
                if (dx > slop && dx > abs(e.y - downY)) sideways = true
            }
        }
        return !sideways && super.onInterceptTouchEvent(e)
    }
}
