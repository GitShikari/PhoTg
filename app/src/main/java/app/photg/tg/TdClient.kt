package app.photg.tg

import android.content.Context
import android.os.Build
import android.util.Log
import app.photg.BuildConfig
import io.github.up9cloud.td.JsonClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class TdException(val code: Int, message: String) : Exception("TDLib error $code: $message")

/** Thin coroutine wrapper over TDLib's JSON interface. One instance per process. */
class TdClient private constructor(private val ctx: Context) {

    companion object {
        private const val TAG = "PhoTg/Td"
        @Volatile private var instance: TdClient? = null
        fun get(ctx: Context): TdClient =
            instance ?: synchronized(this) {
                instance ?: TdClient(ctx.applicationContext).also { instance = it; it.start() }
            }
    }

    private var clientId = 0
    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()

    private val _auth = MutableStateFlow("authorizationStateWaitTdlibParameters")
    /** The current authorization state's @type. */
    val authState: StateFlow<String> = _auth

    private val _updates = MutableSharedFlow<JSONObject>(
        extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val updates: SharedFlow<JSONObject> = _updates

    /** Pending sends: temporary message id -> result (final message, or failure). */
    private val sends = ConcurrentHashMap<Long, CompletableDeferred<JSONObject>>()
    /** Send results that arrived before the waiter registered. */
    private val earlySends = ConcurrentHashMap<Long, JSONObject>()

    private fun start() {
        JsonClient.td_execute("""{"@type":"setLogVerbosityLevel","new_verbosity_level":1}""")
        clientId = JsonClient.td_create_client_id()
        Thread({ receiveLoop() }, "td-receive").apply { isDaemon = true; start() }
        // Any request makes TDLib start emitting updates.
        sendRaw(JSONObject().put("@type", "getOption").put("name", "version"))
    }

    private fun receiveLoop() {
        while (true) {
            val raw = JsonClient.td_receive(10.0) ?: continue
            val obj = try { JSONObject(raw) } catch (e: Exception) { continue }
            val extra = obj.optString("@extra", "")
            if (extra.isNotEmpty()) {
                pending.remove(extra)?.complete(obj)
                continue
            }
            handleUpdate(obj)
        }
    }

    private fun handleUpdate(u: JSONObject) {
        when (u.optString("@type")) {
            "updateAuthorizationState" -> {
                val st = u.getJSONObject("authorization_state").getString("@type")
                Log.i(TAG, "auth: $st")
                if (st == "authorizationStateWaitTdlibParameters") sendParameters()
                if (st == "authorizationStateClosed") {
                    // After logOut TDLib closes the instance; create a fresh one.
                    clientId = JsonClient.td_create_client_id()
                    sendRaw(JSONObject().put("@type", "getOption").put("name", "version"))
                }
                _auth.value = st
            }
            "updateMessageSendSucceeded", "updateMessageSendFailed" -> {
                val old = u.getLong("old_message_id")
                val w = sends.remove(old)
                if (w != null) w.complete(u) else earlySends[old] = u
            }
        }
        _updates.tryEmit(u)
    }

    private fun sendParameters() {
        val dir = File(ctx.filesDir, "td")
        sendRaw(
            JSONObject()
                .put("@type", "setTdlibParameters")
                .put("use_test_dc", false)
                .put("database_directory", File(dir, "db").absolutePath)
                .put("files_directory", File(dir, "files").absolutePath)
                .put("database_encryption_key", "")
                .put("use_file_database", true)
                .put("use_chat_info_database", true)
                .put("use_message_database", true)
                .put("use_secret_chats", false)
                .put("api_id", BuildConfig.TG_API_ID)
                .put("api_hash", BuildConfig.TG_API_HASH)
                .put("system_language_code", Locale.getDefault().language.ifEmpty { "en" })
                .put("device_model", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("system_version", "Android ${Build.VERSION.RELEASE}")
                .put("application_version", BuildConfig.VERSION_NAME)
        )
    }

    private fun sendRaw(req: JSONObject) = JsonClient.td_send(clientId, req.toString())

    /**
     * Sends a request and suspends until its answer. Throws [TdException] on error.
     * FLOOD_WAIT (429) errors are retried automatically after the requested delay.
     */
    suspend fun send(req: JSONObject, timeoutMs: Long = 120_000): JSONObject {
        repeat(5) {
            val id = nextId.getAndIncrement().toString()
            val d = CompletableDeferred<JSONObject>()
            pending[id] = d
            sendRaw(JSONObject(req.toString()).put("@extra", id))
            val res = try {
                withTimeout(timeoutMs) { d.await() }
            } finally {
                pending.remove(id)
            }
            if (res.optString("@type") != "error") return res
            val code = res.optInt("code")
            val msg = res.optString("message")
            if (code == 429) {
                val secs = Regex("""(\d+)""").find(msg)?.value?.toLongOrNull() ?: 30
                Log.w(TAG, "flood wait ${secs}s on ${req.optString("@type")}")
                delay((secs + 1) * 1000)
            } else throw TdException(code, msg)
        }
        throw TdException(429, "Too many flood waits")
    }

    suspend fun call(type: String, vararg params: Pair<String, Any?>): JSONObject {
        val o = JSONObject().put("@type", type)
        for ((k, v) in params) o.put(k, v ?: JSONObject.NULL)
        return send(o)
    }

    /** Waits for the final state of a message that was just sent (temporary id). */
    suspend fun awaitSend(tempMessageId: Long, timeoutMs: Long): JSONObject {
        earlySends.remove(tempMessageId)?.let { return it }
        val d = CompletableDeferred<JSONObject>()
        sends[tempMessageId] = d
        earlySends.remove(tempMessageId)?.let { sends.remove(tempMessageId); return it }
        return try { withTimeout(timeoutMs) { d.await() } } finally { sends.remove(tempMessageId) }
    }

    // ---- Auth ----
    suspend fun setPhone(phone: String) = call("setAuthenticationPhoneNumber", "phone_number" to phone)
    suspend fun checkCode(code: String) = call("checkAuthenticationCode", "code" to code)
    suspend fun checkPassword(pw: String) = call("checkAuthenticationPassword", "password" to pw)
    suspend fun logOut() = call("logOut")

    suspend fun downloadFile(fileId: Int, priority: Int = 16): JSONObject =
        send(obj("downloadFile", "file_id" to fileId, "priority" to priority,
            "offset" to 0, "limit" to 0, "synchronous" to true), timeoutMs = 3 * 3_600_000L)
}

fun JSONObject.typeOf(): String = optString("@type")
fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
fun obj(type: String, vararg params: Pair<String, Any?>): JSONObject =
    JSONObject().put("@type", type).apply { for ((k, v) in params) put(k, v ?: JSONObject.NULL) }
