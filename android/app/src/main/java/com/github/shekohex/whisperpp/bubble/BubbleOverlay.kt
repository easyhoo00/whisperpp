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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.github.shekohex.whisperpp.R
import kotlin.math.abs

/**
 * The floating mic: an accessibility overlay window (needs no "display over other apps" permission),
 * never focusable so the editor and its keyboard keep focus. Tap toggles dictation, drag moves it. While a
 * take can still be dropped, a cancel button sits next to the mic (long press on the mic cancels too); while
 * idle, the optional translate button takes that place.
 * A small panel above the mic shows the live transcript and short notices.
 */
internal class BubbleOverlay(
    private val context: Context,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit,
    private val onCancel: () -> Unit,
    private val onTranslate: () -> Unit,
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
    private val cancel = sideButton(R.drawable.ic_close, R.string.record_action_cancel, 0xE0202124.toInt(), onCancel)
    private val translate =
        sideButton(R.drawable.ic_translate, R.string.bubble_translate_description, 0xFF1A73E8.toInt(), onTranslate)
    private val buttons = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // Placement is physical (left / right edge), so the order must not flip in RTL locales.
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        addView(translate, LinearLayout.LayoutParams(dp(SIDE_SIZE_DP), dp(SIDE_SIZE_DP)))
        addView(cancel, LinearLayout.LayoutParams(dp(SIDE_SIZE_DP), dp(SIDE_SIZE_DP)))
        addView(mic, LinearLayout.LayoutParams(dp(MIC_SIZE_DP), dp(MIC_SIZE_DP)))
    }
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(caption, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        })
        addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
        y = context.resources.displayMetrics.heightPixels / 3
    }

    private var placement = BubblePlacement(anchoredLeft = false, inset = dp(8))
    private var attached = false
    private var notice: String? = null
    private val endNotice = Runnable {
        notice = null
        showInPanel(null)
    }

    /** A view to back the input-connection adapter; never shown. */
    val anchorView: View get() = root

    init {
        setLook(Look.READY, cancellable = false, translatable = false)
        applyPlacement()
        installTouchHandling()
    }

    fun show() {
        if (attached) return
        // The screen may have been folded, unfolded or rotated since the last time.
        placement = placement.reanchored(screenWidth(), dp(MIC_SIZE_DP))
        applyPlacement()
        runCatching { windowManager.addView(root, params) }.onSuccess { attached = true }
    }

    fun hide() {
        if (!attached) return
        if (notice != null) {
            clearNotice()
            showInPanel(null)
        }
        runCatching { windowManager.removeView(root) }
        attached = false
    }

    val isShown: Boolean get() = attached

    /** [cancellable] shows the cancel button next to the mic, [translatable] the translate button. */
    fun setLook(look: Look, cancellable: Boolean, translatable: Boolean) {
        micBackground.setColor(
            when (look) {
                Look.READY -> 0xFF455A64.toInt()
                Look.RECORDING -> 0xFFD93025.toInt()
                Look.PAUSED -> 0xFFF29900.toInt()
                Look.BUSY -> 0xFF1A73E8.toInt()
            }
        )
        mic.alpha = if (look == Look.BUSY) 0.7f else 1f
        cancel.visibility = if (cancellable) View.VISIBLE else View.GONE
        translate.visibility = if (translatable && !cancellable) View.VISIBLE else View.GONE
    }

    fun setCaption(text: String?) {
        // An empty transcript must not wipe a notice; a new one replaces it.
        if (text.isNullOrBlank() && notice != null) return
        clearNotice()
        showInPanel(text)
    }

    /**
     * Shows [text] above the mic for a few seconds. Returns false when the bubble is not on screen.
     */
    fun showNotice(text: String): Boolean {
        if (!attached) return false
        clearNotice()
        notice = text
        showInPanel(text)
        handler.postDelayed(endNotice, NOTICE_MS)
        return true
    }

    private fun clearNotice() {
        handler.removeCallbacks(endNotice)
        notice = null
    }

    private fun showInPanel(text: String?) {
        if (text.isNullOrBlank()) {
            caption.visibility = View.GONE
            caption.text = ""
        } else {
            caption.text = text
            caption.visibility = View.VISIBLE
        }
        updateWindow()
    }

    /** Pins the mic to its edge; the side buttons and the caption go on the side facing the middle. */
    @SuppressLint("RtlHardcoded")
    private fun applyPlacement() {
        val edge = if (placement.anchoredLeft) Gravity.LEFT else Gravity.RIGHT
        params.gravity = Gravity.TOP or edge
        params.x = placement.inset
        root.gravity = edge
        // At most one side button is visible, so their own order does not matter.
        val micIndex = if (placement.anchoredLeft) 0 else buttons.childCount - 1
        if (buttons.indexOfChild(mic) != micIndex) {
            buttons.removeView(mic)
            buttons.addView(mic, micIndex)
        }
        listOf(cancel, translate).forEach { button ->
            (button.layoutParams as LinearLayout.LayoutParams).apply {
                leftMargin = if (placement.anchoredLeft) dp(SIDE_GAP_DP) else 0
                rightMargin = if (placement.anchoredLeft) 0 else dp(SIDE_GAP_DP)
            }
        }
        updateWindow()
    }

    private fun updateWindow() {
        if (attached) runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun screenWidth(): Int = context.resources.displayMetrics.widthPixels

    @SuppressLint("ClickableViewAccessibility")
    private fun installTouchHandling() {
        var downRawX = 0f
        var downRawY = 0f
        var start = placement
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
                    start = placement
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
                        placement = start.draggedBy(dx, screenWidth(), dp(MIC_SIZE_DP))
                        params.x = placement.inset
                        params.y = (startY + dy).toInt().coerceAtLeast(0)
                        updateWindow()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    if (dragging) settleDrag() else if (!longPressed) onTap()
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    if (dragging) settleDrag()
                }
            }
            true
        }
    }

    private fun settleDrag() {
        placement = placement.reanchored(screenWidth(), dp(MIC_SIZE_DP))
        applyPlacement()
    }

    private fun sideButton(@DrawableRes icon: Int, @StringRes description: Int, color: Int, onClick: () -> Unit) =
        ImageView(context).apply {
            setImageResource(icon)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            val pad = dp(12)
            setPadding(pad, pad, pad, pad)
            elevation = dp(6).toFloat()
            contentDescription = context.getString(description)
            visibility = View.GONE
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    private companion object {
        const val MIC_SIZE_DP = 56
        const val SIDE_SIZE_DP = 48

        /** Wide enough that reaching for the mic to finish does not hit cancel. */
        const val SIDE_GAP_DP = 12

        const val NOTICE_MS = 4_000L
    }
}
