package app.photg.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

class Prefs private constructor(ctx: Context) {
    private val sp = ctx.getSharedPreferences("photg", Context.MODE_PRIVATE)

    companion object {
        @Volatile private var inst: Prefs? = null
        fun get(ctx: Context) = inst ?: synchronized(this) {
            inst ?: Prefs(ctx.applicationContext).also { inst = it }
        }
    }

    /** Stable id for this install; written into the group description as `#photg device=<id>`. */
    val deviceId: String
        get() = sp.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            sp.edit().putString("device_id", it).apply()
        }

    private val _chatId = MutableStateFlow(sp.getLong("chat_id", 0L))
    val chatId: StateFlow<Long> = _chatId
    fun setChat(id: Long) {
        sp.edit().putLong("chat_id", id).putBoolean("indexed_$id", false).apply()
        _chatId.value = id
    }

    fun isIndexed(chatId: Long) = sp.getBoolean("indexed_$chatId", false)
    fun setIndexed(chatId: Long) = sp.edit().putBoolean("indexed_$chatId", true).apply()

    var requireCharging: Boolean
        get() = sp.getBoolean("require_charging", true)
        set(v) = sp.edit().putBoolean("require_charging", v).apply()

    var autoSync: Boolean
        get() = sp.getBoolean("auto_sync", true)
        set(v) = sp.edit().putBoolean("auto_sync", v).apply()

    fun clearAccount() {
        sp.edit().remove("chat_id").apply()
        _chatId.value = 0L
    }
}
