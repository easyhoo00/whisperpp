package com.github.shekohex.whisperpp.bubble

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.annotation.RequiresApi
import com.github.shekohex.whisperpp.R
import com.github.shekohex.whisperpp.app.appContainer
import com.github.shekohex.whisperpp.data.PreferenceKeys.DISCLOSURE_SHOWN_DICTATION_AUDIO
import com.github.shekohex.whisperpp.dictation.FocusKey
import com.github.shekohex.whisperpp.domain.dictation.SessionState
import com.github.shekohex.whisperpp.ime.ImeComponents
import com.github.shekohex.whisperpp.ime.ImeHost
import com.github.shekohex.whisperpp.ime.KeyboardStateProjector
import com.github.shekohex.whisperpp.ime.showShortToast
import com.github.shekohex.whisperpp.privacy.SecureFieldDetector
import com.github.shekohex.whisperpp.ui.keyboard.RecordIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

private const val TAG = "WhisperBubble"
private const val HIDE_DELAY_MS = 600L

/**
 * Floating-bubble dictation (Wispr Flow style): the user keeps their own keyboard; a mic bubble appears
 * while a text field has input and the keyboard is up, and the transcript is written through the accessibility service's
 * input connection (Android 13+). Reuses the keyboard's whole dictation stack ([ImeComponents]) behind
 * an [ImeHost] backed by this service, so providers, dictionary, replacements, enhancement and history
 * behave exactly as in the keyboard.
 */
class BubbleAccessibilityService : AccessibilityService() {
    private val scope = MainScope() + Dispatchers.Main.immediate
    private val handler = Handler(Looper.getMainLooper())

    private var overlay: BubbleOverlay? = null
    private var adapter: InputConnection? = null
    private var components: ImeComponents? = null
    private var editorInfo: EditorInfo? = null
    private var inputActive = false
    private var keyboardShown = true
    private var busy = false

    /** Apps can keep a field focused after the keyboard closes (map navigation), so focus alone is not enough. */
    private val wanted: Boolean get() = inputActive && keyboardShown

    private val hideRunnable = Runnable { if (!wanted && !busy) overlay?.hide() }

    private val host = object : ImeHost {
        override val context: Context
            get() = this@BubbleAccessibilityService
        override val inputConnection: InputConnection?
            get() = if (inputActive) adapter else null
        override val editorInfo: EditorInfo?
            get() = this@BubbleAccessibilityService.editorInfo
        override val decorView: View?
            get() = overlay?.anchorView

        override fun deleteBackward() {
            adapter?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            adapter?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        }

        override fun switchToPreviousIme() = Unit

        override fun setKeepScreenOn(keepOn: Boolean) = Unit

        override fun hideKeyboard() = Unit
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Log.w(TAG, "bubble needs Android 13+")
            return
        }
        setUp()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun setUp() {
        val bubble = BubbleOverlay(this, onTap = ::onBubbleTap, onLongPress = ::cancelDictation, onCancel = ::cancelDictation)
        overlay = bubble
        adapter = AccessibilityInputConnectionAdapter(bubble.anchorView) { inputMethod?.currentInputConnection }
        val c = ImeComponents(host, scope)
        components = c
        KeyboardStateProjector(scope, c.ui).apply {
            observeRecorder(c.audioRecorder, c.commands::onCaptureError)
            observeSession(c.session, c.sessionEvents::onEvent)
        }
        scope.launch {
            c.session.state.collect { state ->
                busy = c.session.isBusy
                bubble.setLook(lookFor(state), cancellable = canDiscard(state))
                if (!busy && !wanted) scheduleHide()
            }
        }
        scope.launch { c.session.liveTranscript.collect { bubble.setCaption(it) } }
        scope.launch {
            // The field was gone when the text was ready: keep it on the clipboard instead.
            c.session.pendingCommit.collect { text -> if (text != null) c.router.onPendingCommitCopy() }
        }
        c.session.onWindowShown()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onCreateInputMethod(): InputMethod = BubbleInputMethod()

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private inner class BubbleInputMethod : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            onEditorStarted(attribute, restarting)
        }

        override fun onFinishInput() {
            super.onFinishInput()
            onEditorFinished()
        }
    }

    private fun onEditorStarted(attribute: EditorInfo, restarting: Boolean) {
        val c = components ?: return
        editorInfo = attribute
        val focusKey = FocusKey.from(attribute, c.focusIdentity.onStartInput(restarting))
        c.keyboardModes.onPackageChanged(attribute.packageName)
        if (focusKey != c.lastFocusKey) {
            c.lastFocusKey = focusKey
            c.session.onFocusChanged(focusKey)
        }
        val usable = focusKey != null && attribute.inputType != 0 &&
            !SecureFieldDetector.detect(attribute).isSecure &&
            attribute.packageName != packageName
        inputActive = usable
        keyboardShown = readKeyboardShown()
        updateVisibility()
    }

    private fun onEditorFinished() {
        inputActive = false
        (adapter as? AccessibilityInputConnectionAdapter)?.dropPending()
        scheduleHide()
    }

    private fun updateVisibility() {
        if (wanted) {
            handler.removeCallbacks(hideRunnable)
            overlay?.show()
        } else {
            scheduleHide()
        }
    }

    /** Looks only at the types of the windows on screen, never at their content. */
    private fun readKeyboardShown(): Boolean {
        val config = resources.configuration
        return KeyboardPresence.isShown(
            windowTypes = windows.map { it.type },
            hardwareKeyboard = config.keyboard == Configuration.KEYBOARD_QWERTY &&
                config.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO,
        )
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, HIDE_DELAY_MS)
    }

    private fun onBubbleTap() {
        val c = components ?: return
        when (val state = c.session.state.value) {
            is SessionState.Idle, is SessionState.Error, SessionState.Cancelled -> scope.launch { startDictation() }
            is SessionState.Recording -> c.router.onRecordIntent(RecordIntent.Stop)
            else -> Log.i(TAG, "tap ignored in $state")
        }
    }

    private fun cancelDictation() {
        val c = components ?: return
        if (!c.session.isBusy) return
        val discards = canDiscard(c.session.state.value)
        c.router.onRecordIntent(RecordIntent.Cancel)
        if (discards) showShortToast(getString(R.string.bubble_cancelled))
    }

    /** Later states only skip the enhancement and still insert the raw transcript, so they offer no cancel button. */
    private fun canDiscard(state: SessionState): Boolean =
        state is SessionState.Starting || state is SessionState.Recording || state is SessionState.Transcribing

    private suspend fun startDictation() {
        val c = components ?: return
        if (!inputActive) {
            showShortToast(getString(R.string.bubble_no_field))
            return
        }
        // The first-use notice is shown by the keyboard UI, which the bubble does not have.
        val disclosed = appContainer.settingsDataStore.data.first()[DISCLOSURE_SHOWN_DICTATION_AUDIO] ?: false
        if (!disclosed) {
            showShortToast(getString(R.string.bubble_disclosure_needed))
            return
        }
        c.router.onPressStart(locked = true)
    }

    private fun lookFor(state: SessionState): BubbleOverlay.Look = when (state) {
        is SessionState.Idle, is SessionState.Error, SessionState.Cancelled -> BubbleOverlay.Look.READY
        is SessionState.Recording -> if (state.paused) BubbleOverlay.Look.PAUSED else BubbleOverlay.Look.RECORDING
        else -> BubbleOverlay.Look.BUSY
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED || components == null) return
        val shown = readKeyboardShown()
        if (shown == keyboardShown) return
        keyboardShown = shown
        updateVisibility()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        overlay?.hide()
        components?.session?.onCancel()
        components?.disclosureGate?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
