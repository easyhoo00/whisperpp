package com.github.shekohex.whisperpp.bubble

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.github.shekohex.whisperpp.R
import kotlin.math.abs

/**
 * The floating mic: an accessibility overlay window (needs no "display over other apps" permission),
 * never focusable so the editor and its keyboard keep focus. Tap toggles dictation, long press cancels,
 * drag moves it. A small panel above the mic shows the live transcript.
 */
internal class BubbleOverlay(
    private val context: Context,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit,
) {
    enum class Look { READY, RECORDING, PAUSED, BUSY }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()

    private val micBackground = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val mic = ImageView(context).apply {
        setImageResource(R.drawable.ic_mic)
        setColorFilter(Color.WHITE)
        background = micBackground
        val pad = dp(14)
        setPadding(pad, pad, pad, pad)
        elevation = dp(6).toFloat()
        contentDescription = context.getString(R.string.bubble_mic_description)
    }
    private val caption = TextView(context).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        maxLines = 4
        ellipsize = TextUtils.TruncateAt.START
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(0xE0202124.toInt())
        }
        val pad = dp(10)
        setPadding(pad, pad / 2, pad, pad / 2)
        maxWidth = context.resources.displayMetrics.widthPixels * 3 / 4
        visibility = View.GONE
    }
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.END
        addView(caption, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        })
        addView(FrameLayout(context).apply { addView(mic, FrameLayout.LayoutParams(dp(56), dp(56))) })
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.END
        x = dp(8)
        y = context.resources.displayMetrics.heightPixels / 3
    }

    private var attached = false

    /** A view to back the input-connection adapter; never shown. */
    val anchorView: View get() = root

    init {
        setLook(Look.READY)
        installTouchHandling()
    }

    fun show() {
        if (attached) return
        runCatching { windowManager.addView(root, params) }.onSuccess { attached = true }
    }

    fun hide() {
        if (!attached) return
        runCatching { windowManager.removeView(root) }
        attached = false
    }

    val isShown: Boolean get() = attached

    fun setLook(look: Look) {
        micBackground.setColor(
            when (look) {
                Look.READY -> 0xFF455A64.toInt()
                Look.RECORDING -> 0xFFD93025.toInt()
                Look.PAUSED -> 0xFFF29900.toInt()
                Look.BUSY -> 0xFF1A73E8.toInt()
            }
        )
        mic.alpha = if (look == Look.BUSY) 0.7f else 1f
    }

    fun setCaption(text: String?) {
        if (text.isNullOrBlank()) {
            caption.visibility = View.GONE
            caption.text = ""
        } else {
            caption.text = text
            caption.visibility = View.VISIBLE
        }
        if (attached) runCatching { windowManager.updateViewLayout(root, params) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installTouchHandling() {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        val longPress = Runnable {
            if (!dragging) {
                longPressed = true
                onLongPress()
            }
        }
        mic.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    longPressed = false
                    handler.postDelayed(longPress, longPressMs)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        handler.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        // Gravity END: x grows to the left.
                        params.x = (startX - dx).toInt().coerceAtLeast(0)
                        params.y = (startY + dy).toInt().coerceAtLeast(0)
                        if (attached) runCatching { windowManager.updateViewLayout(root, params) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    if (!dragging && !longPressed) onTap()
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
            }
            true
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()
}
