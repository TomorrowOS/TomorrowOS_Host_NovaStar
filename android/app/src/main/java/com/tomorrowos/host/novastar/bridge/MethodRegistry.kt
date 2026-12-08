package com.tomorrowos.host.novastar.bridge

import org.json.JSONArray
import org.json.JSONObject

typealias Completion = (Result<Any?>) -> Unit

/** The thread a method runs on. */
enum class ThreadKind {
    /** The WebView's own bridge thread. Only for quick work that touches no UI. */
    BRIDGE,

    /** The main thread. Needed for anything that touches a view or the player. */
    MAIN,

    /** A worker thread, for disk and network work. */
    IO
}

/** Lets a long call report progress back to the page. */
class CallContext(val progress: (Any?) -> Unit) {
    companion object {
        val NONE = CallContext { }
    }
}

class MethodSpec(
    val thread: ThreadKind,
    /** True if the page may call it with callSync and wait for the answer. */
    val allowSync: Boolean,
    val run: (JSONObject, CallContext, Completion) -> Unit
)

/**
 * The list of methods the page can call. Each feature registers its own methods,
 * so a new Android version or device can replace one feature without touching the
 * bridge.
 */
class MethodRegistry {
    private val methods = HashMap<String, MethodSpec>()

    /** A method that finishes later and may report progress. */
    fun async(name: String, thread: ThreadKind = ThreadKind.IO, run: (JSONObject, CallContext, Completion) -> Unit) {
        methods[name] = MethodSpec(thread, false, run)
    }

    /** A method that returns a value when its work is done, but is never called with callSync. */
    fun task(name: String, thread: ThreadKind = ThreadKind.IO, fn: (JSONObject) -> Any?) {
        methods[name] = MethodSpec(thread, false) { args, _, done ->
            try {
                done(Result.success(fn(args)))
            } catch (error: Exception) {
                done(Result.failure(error))
            }
        }
    }

    /** A method that answers at once. The page may call it with call or callSync. */
    fun sync(name: String, thread: ThreadKind = ThreadKind.BRIDGE, fn: (JSONObject) -> Any?) {
        methods[name] = MethodSpec(thread, true) { args, _, done ->
            try {
                done(Result.success(fn(args)))
            } catch (error: Exception) {
                done(Result.failure(error))
            }
        }
    }

    fun get(name: String): MethodSpec? = methods[name]
}

/** Writes the values the methods return as JSON text. */
object Json {
    fun encode(value: Any?): String {
        return when (value) {
            null, JSONObject.NULL -> "null"
            is JSONObject -> value.toString()
            is JSONArray -> value.toString()
            is String -> JSONObject.quote(value)
            is Boolean -> value.toString()
            is Int, is Long -> value.toString()
            is Number -> {
                val number = value.toDouble()
                if (number.isNaN() || number.isInfinite()) "null" else value.toString()
            }
            is Map<*, *> -> {
                val obj = JSONObject()
                for ((key, item) in value) obj.put(key.toString(), wrap(item))
                obj.toString()
            }
            is List<*> -> {
                val array = JSONArray()
                for (item in value) array.put(wrap(item))
                array.toString()
            }
            else -> JSONObject.quote(value.toString())
        }
    }

    private fun wrap(value: Any?): Any {
        return when (value) {
            null -> JSONObject.NULL
            is Map<*, *> -> JSONObject(encode(value))
            is List<*> -> JSONArray(encode(value))
            else -> value
        }
    }

    fun error(message: String, code: String? = null): JSONObject {
        val obj = JSONObject()
        obj.put("message", message)
        if (code != null) obj.put("code", code)
        return obj
    }
}
