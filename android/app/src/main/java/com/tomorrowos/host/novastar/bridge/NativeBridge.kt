package com.tomorrowos.host.novastar.bridge

import android.webkit.JavascriptInterface
import com.tomorrowos.host.novastar.HostExecutors
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The object the WebView sees as window.TomorrowOSNative.
 *
 * WebView puts this object into every frame, including the application's frame.
 * A call is only answered when it carries the token that the app wrote into the
 * host page. The application page is on another origin and cannot read that token.
 *
 * Answers go back by running window.__tosNative.* in the page.
 */
class NativeBridge(
    private val registry: MethodRegistry,
    private val token: String,
    private val executors: HostExecutors,
    /** Runs a script in the host page. Must be safe to call from any thread. */
    private val runScript: (String) -> Unit
) {
    private val tokenBytes = token.toByteArray(Charsets.UTF_8)

    @JavascriptInterface
    fun call(callerToken: String?, id: Int, method: String?, argsJson: String?) {
        if (!tokenMatches(callerToken)) return
        val name = method.orEmpty()
        val spec = registry.get(name)
        if (spec == null) {
            reply(id, Result.failure(IllegalArgumentException("Unknown method: $name")))
            return
        }
        val args = parseArgs(argsJson)
        if (args == null) {
            reply(id, Result.failure(IllegalArgumentException("Arguments are not valid JSON")))
            return
        }
        val answered = AtomicBoolean(false)
        val completion: Completion = { result ->
            if (answered.compareAndSet(false, true)) reply(id, result)
        }
        val context = CallContext { data -> sendProgress(id, data) }
        dispatch(spec, args, context, completion)
    }

    @JavascriptInterface
    fun callSync(callerToken: String?, method: String?, argsJson: String?): String {
        if (!tokenMatches(callerToken)) return syncError("Not allowed")
        val spec = registry.get(method.orEmpty()) ?: return syncError("Unknown method: ${method.orEmpty()}")
        if (!spec.allowSync) return syncError("Method is not available synchronously")
        val args = parseArgs(argsJson) ?: return syncError("Arguments are not valid JSON")

        val outcome = AtomicReference<Result<Any?>?>(null)
        val latch = CountDownLatch(1)
        val completion: Completion = { result ->
            outcome.compareAndSet(null, result)
            latch.countDown()
        }
        dispatch(spec, args, CallContext.NONE, completion)
        if (!latch.await(SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS)) return syncError("Method timed out")

        val result = outcome.get() ?: return syncError("Method returned nothing")
        val failure = result.exceptionOrNull()
        return if (failure != null) {
            syncError(failure.message ?: failure.javaClass.simpleName)
        } else {
            "{\"ok\":true,\"value\":" + Json.encode(result.getOrNull()) + "}"
        }
    }

    /** Sends an event (for example playback ended) to the host page. */
    fun emit(name: String, data: Any?) {
        runScript("window.__tosNative&&window.__tosNative.emit(${JSONObject.quote(name)},${JSONObject.quote(Json.encode(data))});")
    }

    private fun dispatch(spec: MethodSpec, args: JSONObject, context: CallContext, completion: Completion) {
        val task = Runnable {
            try {
                spec.run(args, context, completion)
            } catch (error: Exception) {
                completion(Result.failure(error))
            }
        }
        when (spec.thread) {
            ThreadKind.BRIDGE -> task.run()
            ThreadKind.MAIN -> executors.main.post(task)
            ThreadKind.IO -> executors.io.execute(task)
        }
    }

    private fun reply(id: Int, result: Result<Any?>) {
        val failure = result.exceptionOrNull()
        val ok = failure == null
        val payload = if (ok) {
            Json.encode(result.getOrNull())
        } else {
            Json.error(failure?.message ?: failure?.javaClass?.simpleName ?: "Failed").toString()
        }
        runScript("window.__tosNative&&window.__tosNative.resolve($id,$ok,${JSONObject.quote(payload)});")
    }

    private fun sendProgress(id: Int, data: Any?) {
        runScript("window.__tosNative&&window.__tosNative.progress($id,${JSONObject.quote(Json.encode(data))});")
    }

    private fun parseArgs(json: String?): JSONObject? {
        if (json.isNullOrEmpty()) return JSONObject()
        return try {
            JSONObject(json)
        } catch (error: Exception) {
            null
        }
    }

    private fun syncError(message: String): String {
        val reply = JSONObject()
        reply.put("ok", false)
        reply.put("error", Json.error(message))
        return reply.toString()
    }

    private fun tokenMatches(candidate: String?): Boolean {
        if (candidate == null) return false
        return MessageDigest.isEqual(tokenBytes, candidate.toByteArray(Charsets.UTF_8))
    }

    private companion object {
        const val SYNC_TIMEOUT_MS = 5000L
    }
}
