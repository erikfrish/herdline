package io.github.erikfrish.herdline.core

import org.json.JSONException
import java.io.IOException

/** Why a call to the host failed, for the UI to word: never a code shown as it is. */
sealed interface HostError {
    /** No live link to the node of the call. */
    data object NotConnected : HostError

    /** The host answered, and the answer says nothing the app can read. */
    data object Unreadable : HostError

    /** The host or the native core said no, with its machine [code]. */
    data class Refused(val code: String) : HostError

    /** The call itself failed on the way. */
    data class Io(val cause: Throwable) : HostError
}

/** [error] as a failed [Result]'s exception; an [IOException], so a caller that only knows those still sees one. */
open class HostException(val error: HostError, cause: Throwable? = null) : IOException(textOf(error, cause), cause) {
    companion object {
        private fun textOf(error: HostError, cause: Throwable?) = when (error) {
            HostError.NotConnected -> "not_connected"
            HostError.Unreadable -> "unreadable"
            is HostError.Refused -> error.code
            is HostError.Io -> (cause ?: error.cause).message
        }
    }
}

/** What this failure says: a [HostException]'s own error, any other throwable as [HostError.Io]. */
val Throwable.hostError: HostError get() = (this as? HostException)?.error ?: HostError.Io(this)

internal fun notConnected() = HostException(HostError.NotConnected)

internal fun unreadable(detail: Throwable? = null) = HostException(HostError.Unreadable, detail)

internal fun refused(code: String) = HostException(HostError.Refused(code))

/**
 * One host call as a [Result]: its [IOException] fails as it is, a reply
 * that cannot be read as [HostError.Unreadable].
 */
internal inline fun <T> hostCall(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: IOException) {
    Result.failure(e)
} catch (e: JSONException) {
    Result.failure(unreadable(e))
}
