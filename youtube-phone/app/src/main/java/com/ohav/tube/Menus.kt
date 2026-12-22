package com.ohav.tube

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.json.JSONArray

/** The panels behind the buttons assets/tube.js adds to the browsed page: "More" above the feed, + below it, and the bell. */
object Menus {
    /** The names are the ones tube.js knows (PLACES). */
    private val PLACES = listOf(
        Triple("movies", R.drawable.ic_movies, R.string.movies),
        Triple("sports", R.drawable.ic_sports, R.string.sports),
        Triple("gaming", R.drawable.ic_gaming, R.string.gaming),
        Triple("news", R.drawable.ic_news, R.string.news),
        Triple("playables", R.drawable.ic_playables, R.string.playables),
    )

    fun more(activity: ComponentActivity, go: (String) -> Unit) = list(activity, null, PLACES.map { (name, icon, title) -> Triple(icon, title) { go(name) } })

    fun create(activity: ComponentActivity, upload: () -> Unit, studio: () -> Unit) = list(
        activity, R.string.create,
        listOf(Triple(R.drawable.ic_upload, R.string.upload, upload), Triple(R.drawable.ic_studio, R.string.studio, studio)),
    )

    private fun list(activity: ComponentActivity, title: Int?, items: List<Triple<Int, Int, () -> Unit>>) {
        val sheet = Sheet(activity, title?.let(activity::getString))
        for ((icon, name, act) in items) sheet.content.addView(Row(activity, icon, activity.getString(name)) { sheet.dismiss(); act() })
        sheet.content.setPadding(0, 0, 0, activity.dp(8))
        sheet.show()
    }

    /** [items]: `{text, time, fresh, face, still, url}` as tube.js reads them from YouTube's answer. */
    fun inbox(activity: ComponentActivity, items: JSONArray, open: (String) -> Unit) {
        val sheet = Sheet(activity, activity.getString(R.string.notifications))
        if (items.length() == 0) {
            sheet.content.addView(activity.label(activity.getString(R.string.no_notifications), 14f, R.color.text_dim).apply {
                setPadding(activity.dp(16), activity.dp(16), activity.dp(16), activity.dp(32))
            })
        } else {
            val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            for (i in 0 until items.length().coerceAtMost(40)) {
                val item = items.getJSONObject(i)
                val url = item.optString("url")
                rows.addView(notification(activity, item.optString("text"), item.optString("time"), item.optBoolean("fresh"), item.optString("face"), item.optString("still")).apply {
                    if (url.isNotEmpty()) setOnClickListener { sheet.dismiss(); open(url) }
                })
            }
            sheet.scrolling(rows)
        }
        sheet.show()
    }

    private fun notification(activity: ComponentActivity, text: String, time: String, fresh: Boolean, face: String, still: String) = LinearLayout(activity).apply {
        fun dp(v: Int) = activity.dp(v)
        fun picture(url: String, radius: Int) = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(activity.getColor(R.color.chip)) }
            clipToOutline = true
            if (url.isNotEmpty()) activity.lifecycleScope.launch { Thumbnails.picture(url)?.let(::setImageBitmap) }
        }
        gravity = Gravity.TOP
        setPadding(dp(4), dp(12), dp(16), dp(12))
        setBackgroundResource(R.drawable.ripple_row)
        // The dot of a notification not seen yet.
        addView(View(activity).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            backgroundTintList = ColorStateList.valueOf(activity.getColor(R.color.accent))
            visibility = if (fresh) View.VISIBLE else View.INVISIBLE
        }, LinearLayout.LayoutParams(dp(4), dp(4)).apply { topMargin = dp(18); marginEnd = dp(4) })
        addView(picture(face, 20), LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(activity.label(text, 14f).apply { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END })
            addView(activity.label(time, 12f, R.color.text_dim), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (still.isNotEmpty()) addView(picture(still, 8), LinearLayout.LayoutParams(dp(96), dp(54)).apply { marginStart = dp(12) })
    }
}
