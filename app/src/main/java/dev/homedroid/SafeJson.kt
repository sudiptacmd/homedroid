package dev.homedroid

import org.json.JSONException
import org.json.JSONObject

/** Parses JSON that came over the network. */
object SafeJson {
    /**
     * `org.json` calls itself for every nested value, so a small body of brackets overflows the
     * stack. That is an [Error], which `catch (e: Exception)` misses, and on Android an uncaught one
     * ends the whole app: report it as the malformed input it is.
     */
    fun parse(text: String, read: (String) -> JSONObject = ::JSONObject): JSONObject = try {
        read(text)
    } catch (_: StackOverflowError) {
        throw JSONException("Nested too deeply")
    }
}
