package io.github.erikfrish.herdline.core.json

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/*
 * The JSON readers the wire parsers share. Each keeps the one meaning the
 * copies it replaced had: a missing key and an explicit `null` both read as
 * absent, and what a present value reads as is stated per helper.
 */

/** The string at [key], null when absent or `null`; an empty string stays empty. */
fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else optString(key)

/** The string at [key], null when absent, `null` or empty. */
fun JSONObject.nonEmptyOrNull(key: String): String? = if (isNull(key)) null else optString(key).ifEmpty { null }

/** The long at [key], null when absent or `null`; a value that is no number reads as 0, as [JSONObject.optLong]. */
fun JSONObject.longOrNull(key: String): Long? = if (isNull(key)) null else optLong(key)

/** The number at [key], null when absent, `null` or not a number. */
fun JSONObject.doubleOrNull(key: String): Double? = if (isNull(key)) null else optDouble(key).takeIf { !it.isNaN() }

/** The objects of the array, skipping other elements; none for a null array. */
fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/** The objects of the array, throwing [JSONException] at the first element that is none. */
fun JSONArray.strictObjects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

/** The JSON object [call] returns, or null when the call throws [IOException] or its reply is not JSON. */
inline fun jsonReply(call: () -> String): JSONObject? = try {
    JSONObject(call())
} catch (e: IOException) {
    null
} catch (e: JSONException) {
    null
}
