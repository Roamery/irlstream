package com.irlstream.app.scene

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.util.Log
import android.view.Surface
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * A web page (StreamElements / Streamlabs alerts, widgets) rendered live into a scene layer's Surface, like an
 * OBS browser source. The page lives in a [Presentation] on a private virtual display whose output is [surface],
 * so it keeps running with the screen off or the app in the background, and its transparent background stays
 * transparent. Laid out at [width] x [height] CSS pixels. Sound plays on the phone. Main thread only.
 */
class BrowserSource(
    private val context: Context,
    private val url: String,
    private val width: Int,
    private val height: Int,
    surface: Surface,
) {
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var webView: WebView? = null

    init {
        try {
            val dm = context.getSystemService(DisplayManager::class.java)
            // 160 dpi: one CSS pixel = one pixel, so the page lays out at exactly width x height.
            val vd = dm.createVirtualDisplay("browser-source", width, height, 160, surface, 0)
            display = vd
            presentation = BrowserPresentation(context, vd.display).also { it.show() }
            Log.i(TAG, "Browser source ${width}x$height") // never the URL: alert URLs carry an account token
        } catch (e: Exception) {
            Log.w(TAG, "Cannot start browser source", e)
            release()
        }
    }

    fun release() {
        runCatching { presentation?.dismiss() }
        presentation = null
        webView?.let { wv ->
            runCatching {
                wv.stopLoading()
                wv.loadUrl("about:blank")
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            }
        }
        webView = null
        runCatching { display?.release() }
        display = null
    }

    private inner class BrowserPresentation(ctx: Context, d: android.view.Display) : Presentation(ctx, d) {
        @SuppressLint("SetJavaScriptEnabled")
        override fun onCreate(savedInstanceState: android.os.Bundle?) {
            super.onCreate(savedInstanceState)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setFormat(PixelFormat.TRANSLUCENT)
            }
            val wv = WebView(getContext()).apply {
                setBackgroundColor(Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false // alert sounds and videos start by themselves
                settings.loadWithOverviewMode = false
                settings.useWideViewPort = false
                webViewClient = WebViewClient()
                webChromeClient = WebChromeClient()
                loadUrl(this@BrowserSource.url)
            }
            webView = wv
            setContentView(wv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    companion object {
        private const val TAG = "browser"
    }
}