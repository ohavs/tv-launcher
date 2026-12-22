package com.ohav.tube

import android.content.Context
import android.view.View
import android.webkit.WebView

/** A WebView that is not told the window went away while [keepAlive], so its video plays on in the background. */
class PlayerWebView(context: Context) : WebView(context) {
    var keepAlive = false
    var forgetHistory = false

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(if (keepAlive) View.VISIBLE else visibility)
    }
}
