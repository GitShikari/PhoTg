package app.photg.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.photg.data.PhoTgDb
import app.photg.data.Prefs
import app.photg.data.RemoteItem
import app.photg.media.LocalMedia
import app.photg.media.MediaRepo
import app.photg.sync.SyncEngine
import app.photg.sync.SyncScheduler
import app.photg.tg.PhotgGroup
import app.photg.tg.TdClient
import app.photg.tg.TgRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One tile in a folder: a local file (maybe synced) or a Telegram-only file. */
data class GalleryItem(
    val key: String,
    val local: LocalMedia?,
    val remote: RemoteItem?,
    val takenMs: Long,
) {
    val isVideo get() = local?.isVideo ?: remote?.mime?.startsWith("video") ?: false
    val state get() = when {
        local != null && remote != null -> SyncState.Synced
        local != null -> SyncState.Pending
        else -> SyncState.CloudOnly
    }
}

enum class SyncState { Synced, Pending, CloudOnly }

data class Folder(val name: String, val items: List<GalleryItem>) {
    val synced get() = items.count { it.state == SyncState.Synced }
    val pending get() = items.count { it.state == SyncState.Pending }
    val cloudOnly get() = items.count { it.state == SyncState.CloudOnly }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app
    val td = TdClient.get(app)
    val tg = TgRepo(app)
    val prefs = Prefs.get(app)
    private val dao = PhoTgDb.get(app).dao()

    val authState = td.authState
    val chatId = prefs.chatId
    val syncStatus = SyncEngine.status

    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val groups = MutableStateFlow<List<PhotgGroup>?>(null)

    private val local = MutableStateFlow<List<LocalMedia>>(emptyList())
    private val hashes = dao.hashesFlow().map { l -> l.associate { it.mediaId to it.sha256 } }
    private val remote = chatId.flatMapLatest { if (it == 0L) flowOf(emptyList()) else dao.remoteFlow(it) }

    val folders: StateFlow<List<Folder>> = combine(local, hashes, remote) { loc, h, rem ->
        val remoteBySha = rem.groupBy { it.sha256 }
        val matched = HashSet<String>()
        val items = ArrayList<Pair<String, GalleryItem>>()
        for (m in loc) {
            val sha = h[m.id]
            val r = sha?.let { remoteBySha[it]?.first() }
            if (sha != null && r != null) matched += sha
            items += m.folder to GalleryItem("l${m.id}", m, r, m.takenMs)
        }
        for (r in rem) if (r.sha256 !in matched) {
            items += r.folder to GalleryItem("r${r.messageId}", null, r, r.takenMs)
            matched += r.sha256
        }
        items.groupBy({ it.first }, { it.second })
            .map { (k, v) -> Folder(k, v.sortedByDescending { it.takenMs }) }
            .sortedWith(compareByDescending<Folder> { it.name.startsWith("DCIM") }.thenBy { it.name.lowercase() })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private fun launchBusy(block: suspend () -> Unit) = viewModelScope.launch {
        busy.value = true; error.value = null
        try { block() } catch (e: Exception) { error.value = e.message ?: e.toString() } finally { busy.value = false }
    }

    // ---- Auth ----
    fun submitPhone(p: String) = launchBusy { td.setPhone(p.trim()) }
    fun submitCode(c: String) = launchBusy { td.checkCode(c.trim()) }
    fun submitPassword(p: String) = launchBusy { td.checkPassword(p) }
    fun logOut() = launchBusy {
        SyncScheduler.cancelAll(ctx)
        prefs.clearAccount()
        td.logOut()
    }

    // ---- Group selection ----
    fun loadGroups() = launchBusy { groups.value = tg.findGroups() }

    fun selectGroup(id: Long) {
        prefs.setChat(id)
        SyncScheduler.apply(ctx)
        SyncScheduler.syncNow(ctx, reindex = true)
    }

    fun createGroup(title: String) = launchBusy {
        val id = tg.createGroup(title.trim().ifEmpty { android.os.Build.MODEL }, prefs.deviceId)
        selectGroup(id)
    }

    fun switchGroup() {
        prefs.clearAccount()
        groups.value = null
        SyncScheduler.apply(ctx)
    }

    // ---- Gallery ----
    fun refreshLocal() = viewModelScope.launch(Dispatchers.IO) {
        val media = runCatching { MediaRepo.scan(ctx) }.getOrDefault(emptyList())
        local.value = media
        SyncEngine.hashAll(ctx, media)
    }

    fun syncNow() = SyncScheduler.syncNow(ctx)
    fun reindex() = SyncScheduler.syncNow(ctx, reindex = true)

    suspend fun thumbFor(r: RemoteItem): String? = runCatching { tg.thumbPath(r) }.getOrNull()

    /** Downloads a Telegram-only file into the gallery. */
    fun restore(r: RemoteItem, onDone: (Uri) -> Unit) = launchBusy {
        val uri = withContext(Dispatchers.IO) {
            val f = tg.downloadOriginal(r)
            MediaRepo.saveToGallery(ctx, f, r.name, r.folder, r.mime, r.takenMs).also { f.delete() }
        }
        refreshLocal().join()
        onDone(uri)
    }

    /** Restores every Telegram-only file of a folder. */
    fun restoreFolder(f: Folder) = launchBusy {
        withContext(Dispatchers.IO) {
            for (it in f.items.mapNotNull { i -> i.remote.takeIf { i.local == null } }) {
                val file = tg.downloadOriginal(it)
                MediaRepo.saveToGallery(ctx, file, it.name, it.folder, it.mime, it.takenMs)
                file.delete()
            }
        }
        refreshLocal()
    }

    /** Local copies that are confirmed on Telegram and can be deleted from the phone. */
    fun freeableUris(): List<Uri> = folders.value.flatMap { f ->
        f.items.filter { it.state == SyncState.Synced }.mapNotNull { it.local?.uri }
    }

    fun setRequireCharging(v: Boolean) { prefs.requireCharging = v; SyncScheduler.apply(ctx) }
    fun setAutoSync(v: Boolean) { prefs.autoSync = v; SyncScheduler.apply(ctx) }
}
