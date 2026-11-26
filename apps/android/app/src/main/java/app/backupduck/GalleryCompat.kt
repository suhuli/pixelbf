package app.backupduck

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * pixelbf: gallery publication for Android 8.1/9 (API 27/28), which have no
 * scoped storage. MediaStore there has no IS_PENDING, RELATIVE_PATH or
 * OWNER_PACKAGE_NAME columns, so the Android 10+ protocol is emulated:
 *
 *  - a copy being written lives in /sdcard/BackupDuckPending/ (outside DCIM/,
 *    because Google Photos unconditionally backs up every non-hidden subfolder
 *    under DCIM/ with no opt-out toggle), and its MediaStore row points there;
 *  - releasing "pending" ensures DCIM/BackupDuck/ exists, atomically renames
 *    the file into DCIM/BackupDuck/, repoints the same row so the content URI
 *    recorded by the core stays valid, and queues a single-file MediaScanner
 *    pass to populate dimensions/orientation/duration;
 *  - older pixelbf builds placed pending files in DCIM/BackupDuckPending/;
 *    that legacy path remains recognized for discovery and release so stuck
 *    copies migrate cleanly into DCIM/BackupDuck/ on retry;
 *  - everything inside DCIM/BackupDuck is treated as owned by this app.
 *
 * Android 10+ keeps the upstream code path untouched.
 */
internal object GalleryCompat {
    val legacy: Boolean get() = Build.VERSION.SDK_INT < 29
    const val RELATIVE = "DCIM/BackupDuck/"
    const val DATA = "_data"

    private val scanExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "gallery-compat-scan").apply { isDaemon = true }
    }
    private val imageScanExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "dng")
    private val videoScanExtensions = setOf("mp4", "m4v", "mov", "3gp", "3gpp", "mkv", "webm", "avi")

    @Suppress("DEPRECATION")
    val dir: File get() = File(Environment.getExternalStorageDirectory(), "DCIM/BackupDuck")
    /** Outside DCIM/ so Google Photos never auto-backs up in-progress copies, on the same volume for atomic renameTo(). */
    @Suppress("DEPRECATION")
    val pendingDir: File get() = File(Environment.getExternalStorageDirectory(), "BackupDuckPending")
    /** Legacy pending path from earlier pixelbf builds; still recognized so existing stuck files migrate cleanly. */
    @Suppress("DEPRECATION")
    val legacyPendingDir: File get() = File(Environment.getExternalStorageDirectory(), "DCIM/BackupDuckPending")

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

    private fun inPending(path: String?) = path != null && File(path).parentFile.let { it == pendingDir || it == legacyPendingDir }
    private fun inDelivery(path: String?) = path != null && File(path).parentFile == dir

    fun isPendingPath(path: String?) = inPending(path)
    fun isOwnedPending(context: Context, uri: Uri) = inPending(path(context, uri))
    /** The row is published: file exists directly in the delivery folder. */
    fun isReady(context: Context, uri: Uri): Boolean = path(context, uri).let { inDelivery(it) && File(it!!).isFile }

    data class Found(val uri: Uri, val ready: Boolean)

    fun find(context: Context, collection: Uri, name: String): Found? {
        val ready = File(dir, name).path
        val pending = File(pendingDir, name).path
        val legacyPending = File(legacyPendingDir, name).path
        return checkNotNull(context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID, DATA),
            "$DATA=? OR $DATA=? OR $DATA=?", arrayOf(ready, pending, legacyPending), null)).use { cursor ->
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
        check(dir.isDirectory || dir.mkdirs()) { "storage_permission" }
        check(pendingDir.isDirectory || pendingDir.mkdirs()) { "storage_permission" }
        val file = File(pendingDir, name)
        if (file.exists()) check(file.delete()) { "publication_failed" }
        // Clear any stale media_type=0 row at this pending path so MediaProvider's unique _data index accepts the insert.
        runCatching {
            context.contentResolver.delete(
                MediaStore.Files.getContentUri("external"),
                "$DATA=? AND ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?",
                arrayOf(file.path, MediaStore.Files.FileColumns.MEDIA_TYPE_NONE.toString())
            )
        }
        return checkNotNull(context.contentResolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(DATA, file.path); putAll(dates)
        })) { "publication_failed" }
    }

    /** The legacy equivalent of clearing IS_PENDING. Idempotent after a crash between rename and update. */
    fun release(context: Context, uri: Uri, dates: ContentValues) {
        requireStorageAccess(context)
        check(dir.isDirectory || dir.mkdirs()) { "storage_permission" }
        val current = checkNotNull(path(context, uri)) { "publication_failed" }
        val currentFile = File(current)
        val wasPending = inPending(current)
        val target = if (wasPending) File(dir, currentFile.name) else currentFile
        if (wasPending) {
            if (currentFile.exists()) {
                check(!target.exists()) { "gallery_copy_ambiguous" }
                check(currentFile.renameTo(target)) { "publication_failed" }
                if (currentFile.parentFile == legacyPendingDir) legacyPendingDir.delete()
            }
        }
        check(inDelivery(target.path) && target.isFile) { "publication_failed" }
        check(context.contentResolver.update(uri, ContentValues(dates).apply {
            put(DATA, target.path); put(MediaStore.MediaColumns.SIZE, target.length())
        }, null, null) == 1) { "publication_failed" }
        scheduleScan(context, uri, target, ContentValues(dates))
    }

    @Suppress("DEPRECATION")
    private fun scheduleScan(context: Context, uri: Uri, target: File, dates: ContentValues) {
        val ext = target.extension.lowercase(Locale.ROOT)
        val isImage = uri.toString().startsWith(MediaStore.Images.Media.EXTERNAL_CONTENT_URI.toString())
        val isVideo = uri.toString().startsWith(MediaStore.Video.Media.EXTERNAL_CONTENT_URI.toString())
        if (!((isImage && ext in imageScanExtensions) || (isVideo && ext in videoScanExtensions))) return
        val appContext = context.applicationContext ?: context
        runCatching {
            scanExecutor.execute {
                if (!target.isFile) return@execute
                val latch = CountDownLatch(1)
                runCatching {
                    // Pass null mimeTypes so Android 8.1 MediaFile maps .heic -> image/heif;
                    // passing "image/heic" makes MediaScanner clear media_type to 0 on API 27.
                    MediaScannerConnection.scanFile(appContext, arrayOf(target.path), null) { _, scannedUri ->
                        try {
                            if (scannedUri != null && dates.size() > 0) {
                                runCatching { appContext.contentResolver.update(scannedUri, ContentValues(dates), null, null) }
                            }
                        } finally {
                            latch.countDown()
                        }
                    }
                    latch.await(5, TimeUnit.SECONDS)
                }
            }
        }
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
