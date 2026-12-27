package com.github.shekohex.whisperpp.ime

/** A context that can show short messages in its own window; see [showShortToast]. */
internal interface NoticeHost {
    /** Returns false when the message could not be shown. */
    fun showNotice(message: String): Boolean
}
