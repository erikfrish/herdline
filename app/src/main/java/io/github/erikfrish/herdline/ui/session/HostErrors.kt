package io.github.erikfrish.herdline.ui.session

import androidx.annotation.StringRes
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.HostError
import io.github.erikfrish.herdline.core.hostError

/**
 * The words for a failed host call. A refusal's code reads as [reasonRes]
 * says where this build knows it; any other code, and a failure on the way,
 * is named only as what it is, never shown as the code or the exception text.
 */
@StringRes
internal fun hostErrorRes(error: HostError): Int = when (error) {
    HostError.NotConnected -> R.string.reason_not_connected
    HostError.Unreadable -> R.string.host_error_unreadable
    is HostError.Refused -> reasonRes(error.code).takeUnless { it == R.string.reason_unknown } ?: R.string.host_error_refused
    is HostError.Io -> R.string.host_error_io
}

/**
 * Why a launch in a fresh tab did not happen, for the snackbar: the core's code in words, what the pane's
 * shell said when it said something, and a host's own sentence as it is.
 */
internal fun startFailureText(context: android.content.Context, error: Throwable): String {
    val refusal = error as? io.github.erikfrish.herdline.core.StartRefused
    val words = when (refusal?.reason) {
        "not_found" -> context.getString(R.string.start_reason_not_found)
        "pane_busy" -> context.getString(R.string.start_reason_pane_busy)
        "provision_failed" -> context.getString(R.string.start_reason_provision_failed)
        "start_unconfirmed" -> context.getString(R.string.start_reason_unconfirmed)
        null -> context.getString(hostErrorRes(error.hostError))
        // Herdr answers with its own sentence; a code this build does not know stays a generic refusal.
        else -> refusal.reason.takeIf { ' ' in it } ?: context.getString(hostErrorRes(error.hostError))
    }
    val said = refusal?.detail?.takeIf { it.isNotBlank() }
    return context.getString(R.string.new_tab_start_failed, if (said == null) words else context.getString(R.string.start_said, words, said))
}
