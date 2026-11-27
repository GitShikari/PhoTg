package app.photg.sync

import android.content.Context
import android.util.Log
import app.photg.data.LocalHash
import app.photg.data.PhoTgDb
import app.photg.data.Prefs
import app.photg.media.LocalMedia
import app.photg.media.MediaRepo
import app.photg.tg.CaptionMeta
import app.photg.tg.TgRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class SyncStatus(val running: Boolean = false, val message: String = "", val done: Int = 0, val total: Int = 0)

object SyncEngine {
    private const val TAG = "PhoTg/Sync"
    private val lock = Mutex()
    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status

    /** Hashes local media that has no up-to-date cached hash. Returns mediaId -> sha256. */
    suspend fun hashAll(ctx: Context, media: List<LocalMedia>, onProgress: (Int, Int) -> Unit = { _, _ -> }): Map<Long, String> =
        withContext(Dispatchers.IO) {
            val dao = PhoTgDb.get(ctx).dao()
            val cache = dao.allHashes().associateBy { it.mediaId }
            val out = HashMap<Long, String>()
            val todo = media.filter { m ->
                val h = cache[m.id]
                if (h != null && h.size == m.size && h.modified == m.modified) { out[m.id] = h.sha256; false } else true
            }
            todo.forEachIndexed { i, m ->
                onProgress(i, todo.size)
                try {
                    val sha = MediaRepo.sha256(ctx, m)
                    dao.putHash(LocalHash(m.id, m.size, m.modified, sha))
                    out[m.id] = sha
                } catch (e: Exception) {
                    Log.w(TAG, "hash failed ${m.name}: $e")
                }
            }
            out
        }

    /**
     * Full sync pass: (re)index Telegram if needed, hash local media, upload what's missing.
     * Never deletes anything on Telegram.
     */
    suspend fun run(ctx: Context, forceReindex: Boolean = false, onProgress: (String) -> Unit = {}): Result<Int> =
        lock.withLock {
            withContext(Dispatchers.IO) {
                fun report(msg: String, done: Int = 0, total: Int = 0) {
                    _status.value = SyncStatus(true, msg, done, total); onProgress(msg)
                }
                try {
                    val prefs = Prefs.get(ctx)
                    val chatId = prefs.chatId.value
                    require(chatId != 0L) { "No Telegram group selected" }
                    val tg = TgRepo(ctx)
                    check(tg.awaitReady()) { "Telegram is not logged in" }
                    val dao = PhoTgDb.get(ctx).dao()

                    if (forceReindex || !prefs.isIndexed(chatId)) {
                        report("Reading library from Telegram…")
                        tg.indexRemote(chatId) { report(it) }
                        prefs.setIndexed(chatId)
                    }

                    report("Scanning device…")
                    val media = MediaRepo.scan(ctx)
                    val hashes = hashAll(ctx, media) { i, n -> report("Checking files ${i + 1}/$n", i, n) }

                    val remote = dao.remoteShas(chatId).toHashSet()
                    val queue = media.filter { m -> hashes[m.id]?.let { it !in remote } == true }
                        .distinctBy { hashes[it.id] }
                        .sortedBy { it.takenMs }
                    var uploaded = 0
                    for ((i, m) in queue.withIndex()) {
                        report("Uploading ${m.name} (${i + 1}/${queue.size})", i, queue.size)
                        try {
                            uploadOne(ctx, tg, chatId, m, hashes.getValue(m.id))
                            uploaded++
                        } catch (e: Exception) {
                            Log.e(TAG, "upload failed ${m.name}", e)
                        }
                    }
                    _status.value = SyncStatus(false, if (queue.isEmpty()) "Everything is synced" else "Uploaded $uploaded of ${queue.size}")
                    Result.success(uploaded)
                } catch (e: Exception) {
                    Log.e(TAG, "sync failed", e)
                    _status.value = SyncStatus(false, "Sync failed: ${e.message}")
                    Result.failure(e)
                }
            }
        }

    private suspend fun uploadOne(ctx: Context, tg: TgRepo, chatId: Long, m: LocalMedia, sha: String) {
        val topicId = tg.ensureTopic(chatId, m.folder)
        // TDLib needs a file path. Use the real path when readable, else copy to cache.
        var temp: File? = null
        val path = m.path?.takeIf { File(it).canRead() } ?: run {
            val f = File(ctx.cacheDir, "up_${m.id}_${m.name}")
            ctx.contentResolver.openInputStream(m.uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
            temp = f
            f.absolutePath
        }
        val thumb = MediaRepo.makeThumb(ctx, m)
        try {
            tg.upload(
                chatId, topicId, m.folder, path, m.name, thumb,
                CaptionMeta(sha, "${m.folder}/${m.name}", m.takenMs, m.size, m.mime),
            )
        } finally {
            temp?.delete()
            thumb?.first?.delete()
        }
    }
}
