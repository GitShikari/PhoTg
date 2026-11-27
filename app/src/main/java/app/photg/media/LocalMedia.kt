package app.photg.media

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class LocalMedia(
    val id: Long,
    val uri: Uri,
    val name: String,
    /** Folder relative to storage root, without trailing slash, e.g. "DCIM/Camera". */
    val folder: String,
    val size: Long,
    val takenMs: Long,
    val modified: Long,
    val mime: String,
    val isVideo: Boolean,
    val path: String?,
)

object MediaRepo {

    fun scan(ctx: Context): List<LocalMedia> =
        (query(ctx, MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), false) +
            query(ctx, MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true))
            .sortedByDescending { it.takenMs }

    @Suppress("DEPRECATION")
    private fun query(ctx: Context, base: Uri, video: Boolean): List<LocalMedia> {
        val cols = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATA,
        )
        val out = ArrayList<LocalMedia>()
        ctx.contentResolver.query(
            base, cols, "${MediaStore.MediaColumns.IS_PENDING} = 0", null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val size = c.getLong(3)
                if (size <= 0) continue
                val modified = c.getLong(5) * 1000
                out += LocalMedia(
                    id = id,
                    uri = ContentUris.withAppendedId(base, id),
                    name = c.getString(1) ?: "file_$id",
                    folder = (c.getString(2) ?: "Other").trimEnd('/').ifEmpty { "Other" },
                    size = size,
                    takenMs = c.getLong(4).takeIf { it > 0 } ?: modified,
                    modified = modified,
                    mime = c.getString(6) ?: if (video) "video/mp4" else "image/jpeg",
                    isVideo = video,
                    path = c.getString(7),
                )
            }
        }
        return out
    }

    fun sha256(ctx: Context, m: LocalMedia): String {
        val md = MessageDigest.getInstance("SHA-256")
        ctx.contentResolver.openInputStream(m.uri)!!.use { ins ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Writes a ≤320px JPEG (<200 KB, Telegram's limit for document thumbnails). */
    fun makeThumb(ctx: Context, m: LocalMedia): Triple<File, Int, Int>? = try {
        val bmp = ctx.contentResolver.loadThumbnail(m.uri, Size(320, 320), null)
        val scaled = if (bmp.width > 320 || bmp.height > 320) {
            val s = 320f / maxOf(bmp.width, bmp.height)
            Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true)
        } else bmp
        val f = File(ctx.cacheDir, "thumb_${m.id}.jpg")
        var q = 85
        do {
            FileOutputStream(f).use { scaled.compress(Bitmap.CompressFormat.JPEG, q, it) }
            q -= 15
        } while (f.length() > 190_000 && q > 20)
        Triple(f, scaled.width, scaled.height)
    } catch (e: Exception) {
        null
    }

    /**
     * Copies a downloaded file into MediaStore, at its original folder when Android allows it,
     * otherwise under Pictures/PhoTg/<folder>.
     */
    fun saveToGallery(ctx: Context, src: File, name: String, folder: String, mime: String, takenMs: Long): Uri {
        val video = mime.startsWith("video")
        val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val allowedRoots = if (video) listOf(Environment.DIRECTORY_DCIM, Environment.DIRECTORY_MOVIES, Environment.DIRECTORY_PICTURES)
        else listOf(Environment.DIRECTORY_DCIM, Environment.DIRECTORY_PICTURES)
        val rel = if (allowedRoots.any { folder == it || folder.startsWith("$it/") }) folder
        else "${Environment.DIRECTORY_PICTURES}/PhoTg/$folder"

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$rel/")
            put(MediaStore.MediaColumns.DATE_TAKEN, takenMs)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(collection, values) ?: error("MediaStore insert failed")
        try {
            cr.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            cr.delete(uri, null, null)
            throw e
        }
        return uri
    }
}
