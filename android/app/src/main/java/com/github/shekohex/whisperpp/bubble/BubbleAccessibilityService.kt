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
import androidx.annotation.StringRes
import com.github.shekohex.whisperpp.R
import com.github.shekohex.whisperpp.app.appContainer
import com.github.shekohex.whisperpp.data.PreferenceKeys.ACTIVE_TEXT_MODEL_ID
import com.github.shekohex.whisperpp.data.PreferenceKeys.ACTIVE_TEXT_PROVIDER_ID
import com.github.shekohex.whisperpp.data.PreferenceKeys.BUBBLE_ENABLED
import com.github.shekohex.whisperpp.data.PreferenceKeys.BUBBLE_TRANSLATE_ENABLED
import com.github.shekohex.whisperpp.data.PreferenceKeys.DISCLOSURE_SHOWN_DICTATION_AUDIO
import com.github.shekohex.whisperpp.dictation.FocusKey
import com.github.shekohex.whisperpp.domain.dictation.SessionState
import com.github.shekohex.whisperpp.domain.providers.toProviderUserMessage
import com.github.shekohex.whisperpp.ime.ClipboardAccess
import com.github.shekohex.whisperpp.ime.ImeComponents
import com.github.shekohex.whisperpp.ime.ImeHost
import com.github.shekohex.whisperpp.ime.KeyboardStateProjector
import com.github.shekohex.whisperpp.ime.NoticeHost
import com.github.shekohex.whisperpp.ime.showShortToast
import com.github.shekohex.whisperpp.privacy.SecureFieldDetector
import com.github.shekohex.whisperpp.ui.keyboard.RecordIntent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
class BubbleAccessibilityService : AccessibilityService(), NoticeHost {
    private val scope = MainScope() + Dispatchers.Main.immediate
    private val handler = Handler(Looper.getMainLooper())

    private var overlay: BubbleOverlay? = null
    private var adapter: AccessibilityInputConnectionAdapter? = null
    private var components: ImeComponents? = null
    private var editorInfo: EditorInfo? = null
    private var inputActive = false
    private var keyboardShown = true
    private var busy = false

    /** The user's own on / off switch (app setting or Quick Settings tile); off until the setting is read. */
    private var bubbleEnabled = false
    private var translateEnabled = false
    private var translator: BubbleTranslator? = null
    private var translation: Job? = null
    private var lastTranslation: Translation? = null

    /** What the translate button last replaced, so further taps switch between the two without a new request. */
    private data class Translation(val focus: FocusKey?, val korean: String, val english: String)

    /** Apps can keep a field focused after the keyboard closes (map navigation), so focus alone is not enough. */
    private val wanted: Boolean get() = bubbleEnabled && inputActive && keyboardShown

    private val hideRunnable = Runnable { if (!wanted && !busy && translation == null) overlay?.hide() }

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
        val bubble = BubbleOverlay(
            this,
            onTap = ::onBubbleTap,
            onLongPress = ::cancelCurrent,
            onCancel = ::cancelCurrent,
            onTranslate = ::onTranslateTap,
        )
        overlay = bubble
        adapter = AccessibilityInputConnectionAdapter(bubble.anchorView) { inputMethod?.currentInputConnection }
        val c = ImeComponents(host, scope)
        components = c
        KeyboardStateProjector(scope, c.ui).apply {
            observeRecorder(c.audioRecorder, c.commands::onCaptureError)
            observeSession(c.session, c.sessionEvents::onEvent)
        }
        scope.launch {
            c.session.state.collect {
                busy = c.session.isBusy
                refreshLook()
                if (!busy && !wanted) scheduleHide()
            }
        }
        scope.launch {
            appContainer.settingsDataStore.data
                .map { it[BUBBLE_ENABLED] ?: true }
                .distinctUntilChanged()
                .collect { enabled ->
                    // Turning it off during a dictation or translation lets that finish first (see hideRunnable).
                    bubbleEnabled = enabled
                    updateVisibility()
                }
        }
        translator = createTranslator()
        scope.launch {
            appContainer.settingsDataStore.data
                .map { it[BUBBLE_TRANSLATE_ENABLED] ?: false }
                .distinctUntilChanged()
                .collect { enabled ->
                    translateEnabled = enabled
                    refreshLook()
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

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun onEditorFinished() {
        inputActive = false
        adapter?.dropPending()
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
        if (translation != null) return
        when (val state = c.session.state.value) {
            is SessionState.Idle, is SessionState.Error, SessionState.Cancelled -> scope.launch { startDictation() }
            is SessionState.Recording -> c.router.onRecordIntent(RecordIntent.Stop)
            else -> Log.i(TAG, "tap ignored in $state")
        }
    }

    private fun createTranslator(): BubbleTranslator {
        val container = appContainer
        return BubbleTranslator(
            providers = { container.settingsRepository.providers.first() },
            textSelection = {
                val prefs = container.settingsDataStore.data.first()
                val provider = prefs[ACTIVE_TEXT_PROVIDER_ID]
                val model = prefs[ACTIVE_TEXT_MODEL_ID]
                if (provider != null && model != null) provider to model else null
            },
            hasCredential = { !container.secretsStore.getProviderApiKey(it).isNullOrBlank() },
            connect = { provider, model -> container.providerFactory.enhancement(provider, model) },
            prompt = { resources.openRawResource(R.raw.translation_prompt).bufferedReader().use { it.readText() } },
        )
    }

    /** Replaces the Korean in the field with English, or brings the Korean back if the English is still there. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun onTranslateTap() {
        val c = components ?: return
        if (busy || translation != null) return
        if (!inputActive) return showShortToast(getString(R.string.bubble_no_field))
        if (c.sendBlock.shouldBlock()) return showShortToast(c.blockedNotice())
        val field = adapter?.readField() ?: return showShortToast(getString(R.string.bubble_translate_unreadable))
        val focus = c.lastFocusKey
        val last = lastTranslation
        if (last != null && last.focus == focus) {
            if (field.sameAs(last.english)) return swapField(field, last.korean, R.string.bubble_translate_restored)
            // Unchanged Korean needs no second request: the English is still known.
            if (field.sameAs(last.korean)) return swapField(field, last.english, R.string.bubble_translate_done)
        }
        when {
            field.text.isBlank() -> showShortToast(getString(R.string.bubble_translate_empty))
            field.mayBeCut -> showShortToast(getString(R.string.bubble_translate_too_long))
            !field.hasKorean -> showShortToast(getString(R.string.bubble_translate_no_korean))
            else -> startTranslation(field.text, focus)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun swapField(field: FieldText, text: String, @StringRes notice: Int) {
        if (adapter?.replaceField(field, text) == true) showShortToast(getString(notice))
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun startTranslation(korean: String, focus: FocusKey?) {
        val translator = translator ?: return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                when (val result = translator.translate(korean)) {
                    is BubbleTranslator.Outcome.Translated -> insertTranslation(Translation(focus, korean, result.text))
                    BubbleTranslator.Outcome.NoModel -> showShortToast(getString(R.string.bubble_translate_no_model))
                    BubbleTranslator.Outcome.TimedOut -> showShortToast(getString(R.string.bubble_translate_timed_out))
                    is BubbleTranslator.Outcome.Failed -> showShortToast(
                        result.error?.let { getString(R.string.bubble_translate_failed, it.toProviderUserMessage(this@BubbleAccessibilityService)) }
                            ?: getString(R.string.bubble_translate_failed_plain)
                    )
                }
            } finally {
                translation = null
                refreshLook()
                if (!wanted) scheduleHide()
            }
        }
        translation = job
        refreshLook()
        job.start()
    }

    /** Never overwrites text that changed during the translation; the English goes to the clipboard then. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun insertTranslation(done: Translation) {
        val field = if (inputActive && components?.lastFocusKey == done.focus) adapter?.readField() else null
        val replaced = field != null && field.text == done.korean && adapter?.replaceField(field, done.english) == true
        if (replaced) {
            lastTranslation = done
            showShortToast(getString(R.string.bubble_translate_done))
        } else {
            ClipboardAccess(this).copy(done.english)
            showShortToast(getString(R.string.bubble_translate_copied))
        }
    }

    override fun showNotice(message: String): Boolean = overlay?.showNotice(message) ?: false

    private fun cancelCurrent() {
        val running = translation
        if (running == null) return cancelDictation()
        running.cancel()
        showShortToast(getString(R.string.bubble_translate_cancelled))
    }

    private fun refreshLook() {
        val state = components?.session?.state?.value ?: return
        val translating = translation != null
        val look = if (translating) BubbleOverlay.Look.BUSY else lookFor(state)
        overlay?.setLook(
            look,
            cancellable = translating || canDiscard(state),
            translatable = translateEnabled && look == BubbleOverlay.Look.READY,
        )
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
