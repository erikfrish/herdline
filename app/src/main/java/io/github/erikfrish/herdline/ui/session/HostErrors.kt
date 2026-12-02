package io.github.erikfrish.herdline.ui.session

import androidx.annotation.StringRes
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.HostError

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
