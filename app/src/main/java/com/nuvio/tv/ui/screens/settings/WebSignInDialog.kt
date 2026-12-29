package com.nuvio.tv.ui.screens.settings

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView

/**
 * A sign-in page over the whole screen, for a service that has no code to enter on a phone.
 *
 * Pages like these cannot be used with a remote: their buttons don't take focus. So the arrow keys
 * move a pointer, OK taps where it is, and moving it against the top or bottom edge scrolls.
 */
internal class WebSignInDialog private constructor(
    context: Context,
    hint: String,
    private val onRedirect: (String) -> Boolean,
    onCancel: () -> Unit
) {
    private val dialog = Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    private val web = WebView(context)
    private val pointer = PointerView(context)
    private var closed = false

    init {
        val density = context.resources.displayMetrics.density
        val text = TextView(context).apply {
            this.text = hint
            setTextColor(Color.WHITE)
            setBackgroundColor(0xCC000000.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            val pad = (8 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val root = FrameLayout(context)
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(pointer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(text, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        dialog.setContentView(root)
        dialog.setOnKeyListener { _, _, event -> onKey(event) }
        dialog.setOnCancelListener {
            close()
            onCancel()
        }
        @SuppressLint("SetJavaScriptEnabled")
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                handle(request.url.toString())

            @Deprecated("Called instead of the one above before Android 7")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = handle(url)
        }
    }

    /** Takes the answer out of the page; any other app link has nowhere to go here. */
    private fun handle(url: String): Boolean {
        if (onRedirect(url)) {
            web.post { close() }
            return true
        }
        return !url.startsWith("https://", ignoreCase = true)
    }

    private fun onKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        // Held, the pointer speeds up: slow enough to aim, fast enough to cross the screen.
        val step = pointer.width / 100f * (1 + event.repeatCount.coerceAtMost(12) / 4f)
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) pointer.move(-step, 0f)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) pointer.move(step, 0f)
            KeyEvent.KEYCODE_DPAD_UP -> if (down && !pointer.move(0f, -step)) web.scrollBy(0, -(step * 3).toInt())
            KeyEvent.KEYCODE_DPAD_DOWN -> if (down && !pointer.move(0f, step)) web.scrollBy(0, (step * 3).toInt())
            KeyEvent.KEYCODE_DPAD_CENTER -> if (down && event.repeatCount == 0) tap()
            else -> return false
        }
        return true
    }

    private fun tap() {
        web.requestFocus()
        val time = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, time, time)
        web.postDelayed({ if (!closed) touch(MotionEvent.ACTION_UP, time, SystemClock.uptimeMillis()) }, 60L)
    }

    private fun touch(action: Int, downTime: Long, time: Long) {
        val event = MotionEvent.obtain(downTime, time, action, pointer.pointerX, pointer.pointerY, 0)
        web.dispatchTouchEvent(event)
        event.recycle()
    }

    fun close() {
        if (closed) return
        closed = true
        dialog.setOnCancelListener(null)
        runCatching { dialog.dismiss() }
        web.stopLoading()
        web.destroy()
        // Another profile may sign in to another account.
        CookieManager.getInstance().removeAllCookies(null)
    }

    private class PointerView(context: Context) : View(context) {
        var pointerX = 0f
            private set
        var pointerY = 0f
            private set
        private val radius = 9 * resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC02A9FF.toInt() }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = radius / 4
        }

        /** False when the pointer is already at the edge it would move over. */
        fun move(x: Float, y: Float): Boolean {
            val newX = (pointerX + x).coerceIn(0f, (width - 1f).coerceAtLeast(0f))
            val newY = (pointerY + y).coerceIn(0f, (height - 1f).coerceAtLeast(0f))
            if (newX == pointerX && newY == pointerY) return false
            pointerX = newX
            pointerY = newY
            invalidate()
            return true
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            if (oldw == 0) {
                pointerX = w / 2f
                pointerY = h / 2f
            } else {
                pointerX = pointerX.coerceIn(0f, (w - 1f).coerceAtLeast(0f))
                pointerY = pointerY.coerceIn(0f, (h - 1f).coerceAtLeast(0f))
            }
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawCircle(pointerX, pointerY, radius, fill)
            canvas.drawCircle(pointerX, pointerY, radius, ring)
        }
    }

    companion object {
        /** Null when the device has no web view. */
        fun show(
            context: Context,
            url: String,
            hint: String,
            onRedirect: (String) -> Boolean,
            onCancel: () -> Unit
        ): WebSignInDialog? = try {
            WebSignInDialog(context.activity(), hint, onRedirect, onCancel).apply {
                dialog.show()
                web.requestFocus()
                web.loadUrl(url)
            }
        } catch (_: Exception) {
            null
        }

        /** A window needs the activity itself, not the wrapper that sets the app's language. */
        private tailrec fun Context.activity(): Context = when (this) {
            is Activity -> this
            is ContextWrapper -> baseContext.activity()
            else -> this
        }
    }
}
