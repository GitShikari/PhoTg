package app.photg.tg

import android.content.Context
import android.util.Log
import app.photg.data.PhoTgDb
import app.photg.data.RemoteItem
import app.photg.data.Topic
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.time.Instant

data class PhotgGroup(val chatId: Long, val title: String, val deviceId: String?)

/** Metadata stored in every uploaded document's caption. This is the restore index. */
data class CaptionMeta(val sha256: String, val path: String, val takenMs: Long, val size: Long, val mime: String) {
    fun render(): String = buildString {
        appendLine("#photg v1")
        appendLine("sha256: $sha256")
        appendLine("path: $path")
        appendLine("taken: ${Instant.ofEpochMilli(takenMs)}")
        appendLine("size: $size")
        append("mime: $mime")
    }

    companion object {
        fun parse(text: String): CaptionMeta? {
            if (!text.contains("#photg")) return null
            val kv = text.lines().mapNotNull { l ->
                val i = l.indexOf(':'); if (i <= 0) null else l.substring(0, i).trim() to l.substring(i + 1).trim()
            }.toMap()
            val sha = kv["sha256"] ?: return null
            return CaptionMeta(
                sha256 = sha,
                path = kv["path"] ?: "",
                takenMs = kv["taken"]?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L,
                size = kv["size"]?.toLongOrNull() ?: 0L,
                mime = kv["mime"] ?: "application/octet-stream",
            )
        }
    }
}

class TgRepo(private val ctx: Context) {
    private val td = TdClient.get(ctx)
    private val dao = PhoTgDb.get(ctx).dao()

    suspend fun awaitReady(timeoutMs: Long = 30_000): Boolean = runCatching {
        withTimeout(timeoutMs) { td.authState.first { it == "authorizationStateReady" } }
    }.isSuccess

    /** Finds every supergroup whose description carries the `#photg` marker. */
    suspend fun findGroups(): List<PhotgGroup> {
        val main = obj("chatListMain")
        // loadChats returns error 404 once every chat is loaded.
        repeat(20) {
            try { td.call("loadChats", "chat_list" to main, "limit" to 200) } catch (e: TdException) { return@repeat }
        }
        val ids = td.call("getChats", "chat_list" to main, "limit" to 2000).getJSONArray("chat_ids")
        val out = ArrayList<PhotgGroup>()
        for (i in 0 until ids.length()) {
            val chat = td.call("getChat", "chat_id" to ids.getLong(i))
            val type = chat.getJSONObject("type")
            if (type.typeOf() != "chatTypeSupergroup" || type.optBoolean("is_channel")) continue
            val info = try {
                td.call("getSupergroupFullInfo", "supergroup_id" to type.getLong("supergroup_id"))
            } catch (e: TdException) { continue }
            val desc = info.optString("description")
            if (!desc.contains("#photg")) continue
            val dev = Regex("""device=([\w-]+)""").find(desc)?.groupValues?.get(1)
            out += PhotgGroup(chat.getLong("id"), chat.optString("title"), dev)
        }
        return out
    }

    suspend fun createGroup(title: String, deviceId: String): Long {
        val chat = td.call(
            "createNewSupergroupChat",
            "title" to title,
            "is_forum" to true,
            "is_channel" to false,
            "description" to "#photg device=$deviceId\nPhoTg gallery backup. Each topic is a folder; files are originals sent as documents.",
            "location" to null,
            "message_auto_delete_time" to 0,
            "for_import" to false,
        )
        return chat.getLong("id")
    }

    suspend fun refreshTopics(chatId: Long): List<Topic> {
        dao.clearTopics(chatId)
        var offDate = 0; var offMsg = 0L; var offTopic = 0
        while (true) {
            val res = td.call(
                "getForumTopics", "chat_id" to chatId, "query" to "",
                "offset_date" to offDate, "offset_message_id" to offMsg,
                "offset_forum_topic_id" to offTopic, "limit" to 100,
            )
            val topics = res.getJSONArray("topics").objects()
            for (t in topics) {
                val info = t.getJSONObject("info")
                if (info.optBoolean("is_general")) continue
                dao.putTopic(Topic(chatId, info.getString("name"), info.getInt("forum_topic_id")))
            }
            val nd = res.optInt("next_offset_date"); val nm = res.optLong("next_offset_message_id"); val nt = res.optInt("next_offset_forum_topic_id")
            if (topics.isEmpty() || (nd == 0 && nm == 0L && nt == 0) || (nd == offDate && nm == offMsg && nt == offTopic)) break
            offDate = nd; offMsg = nm; offTopic = nt
        }
        return dao.topics(chatId)
    }

    /** Returns the topic id for a folder, creating the topic if needed. */
    suspend fun ensureTopic(chatId: Long, folder: String): Int {
        val name = folder.take(128)
        dao.topics(chatId).firstOrNull { it.name == name }?.let { return it.topicId }
        refreshTopics(chatId).firstOrNull { it.name == name }?.let { return it.topicId }
        val info = td.call(
            "createForumTopic", "chat_id" to chatId, "name" to name,
            "is_name_implicit" to false, "icon" to obj("forumTopicIcon", "color" to 0x6FB9F0, "custom_emoji_id" to "0"),
        )
        val id = info.getInt("forum_topic_id")
        dao.putTopic(Topic(chatId, name, id))
        return id
    }

    /** Rebuilds the local index of what is stored on Telegram by reading every topic's documents. */
    suspend fun indexRemote(chatId: Long, progress: (String) -> Unit = {}) {
        val topics = refreshTopics(chatId)
        val items = ArrayList<RemoteItem>()
        for (t in topics) {
            progress("Reading topic ${t.name}…")
            var from = 0L
            while (true) {
                val res = td.call(
                    "searchChatMessages", "chat_id" to chatId,
                    "topic_id" to obj("messageTopicForum", "forum_topic_id" to t.topicId),
                    "query" to "", "sender_id" to null, "from_message_id" to from,
                    "offset" to 0, "limit" to 100, "filter" to obj("searchMessagesFilterDocument"),
                )
                res.getJSONArray("messages").objects().mapNotNullTo(items) { parse(it, t.topicId, t.name) }
                val next = res.optLong("next_from_message_id")
                if (next == 0L || next == from) break
                from = next
            }
        }
        dao.clearRemote(chatId)
        dao.putRemote(items)
        Log.i("PhoTg", "indexed ${items.size} remote items in ${topics.size} topics")
    }

    private fun parse(m: JSONObject, topicId: Int, topicName: String): RemoteItem? {
        val content = m.optJSONObject("content") ?: return null
        if (content.typeOf() != "messageDocument") return null
        val meta = CaptionMeta.parse(content.optJSONObject("caption")?.optString("text") ?: "") ?: return null
        val doc = content.getJSONObject("document")
        val thumb = doc.optJSONObject("thumbnail")?.optJSONObject("file")
        val folder = meta.path.substringBeforeLast('/', topicName).ifEmpty { topicName }
        return RemoteItem(
            chatId = m.getLong("chat_id"),
            messageId = m.getLong("id"),
            topicId = topicId,
            folder = folder,
            name = doc.optString("file_name").ifEmpty { meta.path.substringAfterLast('/') },
            sha256 = meta.sha256,
            takenMs = meta.takenMs.takeIf { it > 0 } ?: (m.optLong("date") * 1000),
            size = meta.size,
            mime = doc.optString("mime_type").ifEmpty { meta.mime },
            docFileId = doc.getJSONObject("document").getInt("id"),
            thumbFileId = thumb?.optInt("id") ?: 0,
            thumbPath = thumb?.optJSONObject("local")?.takeIf { it.optBoolean("is_downloading_completed") }?.optString("path"),
        )
    }

    /** Uploads one original as a document with an embedded thumbnail. Returns the stored item. */
    suspend fun upload(
        chatId: Long, topicId: Int, folder: String, filePath: String, name: String,
        thumb: Triple<File, Int, Int>?, meta: CaptionMeta,
    ): RemoteItem {
        val inputDoc = obj(
            "inputDocument",
            "document" to obj("inputFileLocal", "path" to filePath),
            "thumbnail" to thumb?.let { (f, w, h) ->
                obj("inputThumbnail", "thumbnail" to obj("inputFileLocal", "path" to f.absolutePath), "width" to w, "height" to h)
            },
            "disable_content_type_detection" to true,
        )
        val tmp = td.call(
            "sendMessage", "chat_id" to chatId,
            "topic_id" to obj("messageTopicForum", "forum_topic_id" to topicId),
            "input_message_content" to obj(
                "inputMessageDocument",
                "document" to inputDoc,
                "caption" to obj("formattedText", "text" to meta.render(), "entities" to org.json.JSONArray()),
            ),
        )
        // Allow at least 10 minutes, plus ~1 min per 25 MB.
        val timeout = 600_000L + meta.size / 25_000_000 * 60_000
        val res = td.awaitSend(tmp.getLong("id"), timeout)
        if (res.typeOf() == "updateMessageSendFailed") {
            val err = res.optJSONObject("error")
            throw TdException(err?.optInt("code") ?: 0, err?.optString("message") ?: "send failed")
        }
        val item = parse(res.getJSONObject("message"), topicId, folder)
            ?: error("Uploaded message could not be parsed")
        dao.putRemote(listOf(item))
        return item
    }

    /** Returns a local path for the item's thumbnail, downloading it if needed. */
    suspend fun thumbPath(item: RemoteItem): String? {
        item.thumbPath?.takeIf { File(it).exists() }?.let { return it }
        if (item.thumbFileId == 0) return null
        val f = td.downloadFile(item.thumbFileId, priority = 8)
        val p = f.optJSONObject("local")?.optString("path")?.takeIf { it.isNotEmpty() } ?: return null
        dao.setThumbPath(item.chatId, item.messageId, p)
        return p
    }

    /** Downloads the original. Returns the local file. */
    suspend fun downloadOriginal(item: RemoteItem): File {
        val f = td.downloadFile(item.docFileId, priority = 32)
        val p = f.getJSONObject("local").getString("path")
        return File(p)
    }
}
