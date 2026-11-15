package app.backupduck

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * pixelbf: gallery publication for Android 8.1/9 (API 27/28), which have no
 * scoped storage. MediaStore there has no IS_PENDING, RELATIVE_PATH or
 * OWNER_PACKAGE_NAME columns, so the Android 10+ protocol is emulated:
 *
 *  - a copy being written lives in DCIM/BackupDuckPending/ (a separate folder
 *    that must NOT be enabled for backup in Google Photos), and its MediaStore
 *    row points there;
 *  - releasing "pending" renames the file into DCIM/BackupDuck/ and repoints
 *    the same row, so the content URI recorded by the core stays valid;
 *  - everything inside DCIM/BackupDuck is treated as owned by this app.
 *
 * Android 10+ keeps the upstream code path untouched.
 */
internal object GalleryCompat {
    val legacy: Boolean get() = Build.VERSION.SDK_INT < 29
    const val RELATIVE = "DCIM/BackupDuck/"
    const val DATA = "_data"

    @Suppress("DEPRECATION")
    val dir: File get() = File(Environment.getExternalStorageDirectory(), "DCIM/BackupDuck")
    /** A plain sibling folder: hidden folders are indexed differently by the Android 8 media provider. */
    @Suppress("DEPRECATION")
    val pendingDir: File get() = File(Environment.getExternalStorageDirectory(), "DCIM/BackupDuckPending")

    fun hasStorageAccess(context: Context): Boolean = !legacy ||
        context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun requireStorageAccess(context: Context) { check(hasStorageAccess(context)) { "storage_permission" } }

    @Suppress("DEPRECATION")
    fun collection(video: Boolean): Uri =
        if (legacy) { if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI }
        else if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    fun path(context: Context, uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

    private fun inPending(path: String?) = path != null && File(path).parentFile == pendingDir
    private fun inDelivery(path: String?) = path != null && File(path).parentFile == dir

    fun isPendingPath(path: String?) = inPending(path)
    fun isOwnedPending(context: Context, uri: Uri) = inPending(path(context, uri))
    /** The row is published: file exists directly in the delivery folder. */
    fun isReady(context: Context, uri: Uri): Boolean = path(context, uri).let { inDelivery(it) && File(it!!).isFile }

    data class Found(val uri: Uri, val ready: Boolean)

    fun find(context: Context, collection: Uri, name: String): Found? {
        val ready = File(dir, name).path; val pending = File(pendingDir, name).path
        return checkNotNull(context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID, DATA),
            "$DATA=? OR $DATA=?", arrayOf(ready, pending), null)).use { cursor ->
            check(cursor.count <= 1) { "gallery_copy_ambiguous" }
            if (!cursor.moveToFirst()) {
                // A file without an index row (index cleared, app data restored) must
                // never be overwritten by a new asset choosing the same name.
                check(!File(ready).exists()) { "gallery_copy_ambiguous" }
                null
            } else Found(ContentUris.withAppendedId(collection, cursor.getLong(0)), cursor.getString(1) == ready)
        }
    }

    fun insertPending(context: Context, collection: Uri, name: String, mime: String, dates: ContentValues): Uri {
        requireStorageAccess(context)
        check(pendingDir.isDirectory || pendingDir.mkdirs()) { "storage_permission" }
        val file = File(pendingDir, name)
        if (file.exists()) check(file.delete()) { "publication_failed" }
        return checkNotNull(context.contentResolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(DATA, file.path); putAll(dates)
        })) { "publication_failed" }
    }

    /** The legacy equivalent of clearing IS_PENDING. Idempotent after a crash between rename and update. */
    fun release(context: Context, uri: Uri, dates: ContentValues) {
        val current = checkNotNull(path(context, uri)) { "publication_failed" }
        val target = if (inPending(current)) File(dir, File(current).name) else File(current)
        if (inPending(current)) {
            val source = File(current)
            if (source.exists()) {
                check(!target.exists()) { "gallery_copy_ambiguous" }
                check(source.renameTo(target)) { "publication_failed" }
            }
        }
        check(inDelivery(target.path) && target.isFile) { "publication_failed" }
        check(context.contentResolver.update(uri, ContentValues(dates).apply {
            put(DATA, target.path); put(MediaStore.MediaColumns.SIZE, target.length())
        }, null, null) == 1) { "publication_failed" }
    }

    /**
     * Shared storage on Android 8.1 normally refuses utimes() from an app. This
     * receiver is a rooted, dedicated Pixel, so fall back to `su`. Returns false
     * when neither works; embedded EXIF dates are unaffected by that.
     */
    fun stampModified(path: String, captured: Long): Boolean {
        val file = File(path)
        if (file.setLastModified(captured) && file.lastModified() / 1000 == captured / 1000) return true
        return runCatching {
            val stamp = SimpleDateFormat("yyyyMMddHHmm.ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(captured))
            val process = ProcessBuilder("su", "-c", "TZ=UTC touch -m -t $stamp '${path.replace("'", "'\\''")}'")
                .redirectErrorStream(true).start()
            process.outputStream.close()
            process.inputStream.use { stream -> val sink = ByteArray(1024); while (stream.read(sink) >= 0) { /* drain */ } }
            if (!process.waitFor(15, TimeUnit.SECONDS)) { process.destroy(); return@runCatching false }
            process.exitValue() == 0 && file.lastModified() / 1000 == captured / 1000
        }.getOrDefault(false)
    }
}

/** MediaMetadataRetriever is AutoCloseable only from Android 10. */
internal inline fun <T> MediaMetadataRetriever.useCompat(block: (MediaMetadataRetriever) -> T): T =
    try { block(this) } finally { runCatching { release() } }

internal fun android.content.pm.PackageInfo.versionCodeCompat(): Long =
    androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(this)

internal var android.view.View.headingCompat: Boolean
    get() = androidx.core.view.ViewCompat.isAccessibilityHeading(this)
    set(value) = androidx.core.view.ViewCompat.setAccessibilityHeading(this, value)
