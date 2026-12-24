package com.ohav.tubetv

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/** The app's own panel over YouTube, for a remote: a title, a text, a progress line and choices one under the other. */
class Panel(private val activity: Activity) : Dialog(activity, R.style.Theme_Tube_Panel) {
    class Choice(val text: String, val act: () -> Unit)

    private val density = activity.resources.displayMetrics.density
    private val title = label(22f, R.color.text)
    private val text = label(16f, R.color.text_dim).apply { setPadding(0, dp(8), 0, 0); setLineSpacing(0f, 1.15f) }
    private val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        progressTintList = ColorStateList.valueOf(activity.getColor(R.color.red))
        indeterminateTintList = progressTintList
    }
    private val choices = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(16), 0, 0) }
    private var ownBack = false

    init {
        setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.panel)
            setPadding(dp(28), dp(24), dp(28), dp(24))
            addView(title)
            addView(text)
            addView(bar, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(16) })
            addView(choices)
        })
        window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(dp(440), ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
    }

    /** [progress]: null = no line, below 0 = busy without a number. */
    fun fill(title: String, text: String?, progress: Int? = null, rows: List<Choice> = emptyList()): Panel {
        this.title.text = title
        this.text.text = text
        this.text.visibility = if (text == null) View.GONE else View.VISIBLE
        bar.visibility = if (progress == null) View.GONE else View.VISIBLE
        bar.isIndeterminate = progress != null && progress < 0
        if (progress != null && progress >= 0) bar.progress = progress
        // The same rows again (a switch was turned): the focus stays where it is.
        val at = choices.focusedChild?.let(choices::indexOfChild)?.takeIf { choices.childCount == rows.size } ?: 0
        choices.removeAllViews()
        for (row in rows) choices.addView(label(17f, R.color.row_text).apply {
            this.text = row.text
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundResource(R.drawable.row)
            setOnClickListener { row.act() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        choices.getChildAt(at)?.requestFocus()
        return this
    }

    /** The panel opens while Back is still held down: that press is not for it. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) ownBack = true
            if (!ownBack) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun label(size: Float, color: Int) = TextView(activity).apply {
        textSize = size
        setTextColor(activity.getColorStateList(color))
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }

    private fun dp(v: Int) = (v * density).toInt()
}
