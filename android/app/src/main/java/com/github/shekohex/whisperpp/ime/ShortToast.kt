package com.github.shekohex.whisperpp.ime

import android.content.Context
import android.widget.Toast
import com.github.shekohex.whisperpp.R

/** Prefers the context's own [NoticeHost]: Android drops toasts of an app whose notifications are off. */
internal fun Context.showShortToast(message: String) {
    if ((this as? NoticeHost)?.showNotice(message) == true) return
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

internal fun Context.showSetupRequiredToast() {
    showShortToast(getString(R.string.toast_setup_required_stt))
}
