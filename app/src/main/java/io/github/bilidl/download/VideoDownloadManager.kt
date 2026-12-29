package io.github.bilidl.download

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import io.github.bilidl.net.BiliApiClient
import io.github.bilidl.net.DownloadQualityOption
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class DownloadRequest(
    val bvid: String,
    val cid: Long,
    val pageIndex: Int,
    val title: String,
    val outputBaseName: String,
    val option: DownloadQualityOption,
    val overwriteExisting: Boolean = false,
)

sealed interface EnqueueResult {
    data class Enqueued(val taskId: String) : EnqueueResult
    data object AlreadyInQueue : EnqueueResult
}

private data class ExportedMedia(
    val displayPath: String,
    val contentUri: String,
    val sizeBytes: Long,
)

object VideoDownloadManager {
    private const val TAG = "BiliDL_Download"
    private const val SAVE_DIR = "BiliDL"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val queueExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bilidl-dl-queue").apply { isDaemon = true }
    }
    private val notificationSeq = AtomicInteger(2000)

    fun enqueueDownload(
        activity: Activity,
        request: DownloadRequest,
        onProgress: (message: String, percent: Int, finished: Boolean) -> Unit,
    ): EnqueueResult {
        val isAudioOnly = request.option.isAudioOnly
        if (DownloadHistoryStore.isMediaActive(request.bvid, request.cid, isAudioOnly)) {
            postProgress(
                activity,
                onProgress,
                if (isAudioOnly) "该音轨已在下载队列中" else "该视频已在下载队列中",
                -1,
                true,
            )
            return EnqueueResult.AlreadyInQueue
        }

        val appContext = activity.applicationContext
        val now = System.currentTimeMillis()
        val taskId = "${request.bvid}_${request.cid}_${if (isAudioOnly) "a" else "v"}_$now"
        val notificationId = notificationSeq.incrementAndGet()
        val initialExt = if (isAudioOnly) "m4a" else "mp4"
        val initialMime = if (isAudioOnly) "audio/mp4" else "video/mp4"
        val initialFileName = "${request.outputBaseName}.$initialExt"
        val displayTitle = request.title.ifBlank { request.bvid }

        var currentRecord = DownloadRecord(
            id = taskId,
            bvid = request.bvid,
            cid = request.cid,
            pageIndex = request.pageIndex,
            title = displayTitle,
            qn = request.option.qn,
            qualityDesc = request.option.description,
            codecLabel = request.option.codecLabel,
            fileName = initialFileName,
            savedPath = "",
            contentUri = "",
            sizeBytes = request.option.estimatedBytes,
            status = DownloadStatus.QUEUED,
            progress = 0,
            statusText = "排队中…",
            createdAtMs = now,
            finishedAtMs = 0L,
            isAudioOnly = isAudioOnly,
            mimeType = initialMime,
        )
        DownloadHistoryStore.putActive(currentRecord)
        DownloadNotifier.notifyProgress(
            context = appContext,
            notificationId = notificationId,
            title = displayTitle,
            detail = "等待下载…",
            percent = 0,
            indeterminate = true,
            force = true,
        )
        postProgress(activity, onProgress, "已加入队列…", 0, false)

        queueExecutor.submit {
            val tempDir = File(appContext.cacheDir, "bilidl_dl").apply { mkdirs() }
            val videoFile = File(tempDir, "v_$now.m4s")
            val audioFile = File(tempDir, "a_$now.m4s")
            val muxedFile = File(tempDir, "out_$now.mp4")
            val muxedAudioFile = File(tempDir, "out_$now.m4a")

            fun updateRunning(status: DownloadStatus, msg: String, pct: Int, forceNotify: Boolean = false) {
                currentRecord = currentRecord.copy(
                    status = status,
                    progress = pct.coerceIn(0, 100),
                    statusText = msg,
                )
                DownloadHistoryStore.putActive(currentRecord)
                DownloadNotifier.notifyProgress(
                    context = appContext,
                    notificationId = notificationId,
                    title = displayTitle,
                    detail = msg,
                    percent = pct,
                    indeterminate = false,
                    force = forceNotify,
                )
                postProgress(activity, onProgress, msg, pct, false)
            }

            try {
                val option = request.option
                val startTimeMs = System.currentTimeMillis()
                val vDone = AtomicLong(0L)
                val vTotal = AtomicLong(0L)
                val aDone = AtomicLong(0L)
                val aTotal = AtomicLong(0L)

                fun notifyDownloadProgress() {
                    val downloaded = vDone.get() + aDone.get()
                    val total = vTotal.get() + aTotal.get()
                    val elapsedSec = ((System.currentTimeMillis() - startTimeMs).coerceAtLeast(200L)) / 1000.0
                    val speedText = formatSpeed(downloaded / elapsedSec)
                    val pct = if (total > 0L) {
                        ((downloaded * 90L) / total).toInt().coerceIn(0, 90)
                    } else {
                        0
                    }
                    val sizeText = if (total > 0L) {
                        "${formatBytes(downloaded)} / ${formatBytes(total)}"
                    } else {
                        formatBytes(downloaded)
                    }
                    updateRunning(DownloadStatus.DOWNLOADING, "下载中 $sizeText ($speedText)", pct)
                }

                val readyFile: File
                val finalFileName: String
                val finalMimeType: String

                if (option.isAudioOnly) {
                    updateRunning(DownloadStatus.DOWNLOADING, "正在下载音轨…", 0, forceNotify = true)
                    BiliApiClient.downloadToFile(option.audioUrls, audioFile) { done, total ->
                        aDone.set(done)
                        if (total > 0L) aTotal.set(total)
                        notifyDownloadProgress()
                    }

                    if (hasRawFlacHeader(audioFile)) {
                        readyFile = audioFile
                        finalFileName = "${request.outputBaseName}.flac"
                        finalMimeType = "audio/flac"
                    } else if (option.isAudioMuxCompatible) {
                        updateRunning(DownloadStatus.MUXING, "正在封装 M4A…", 93, forceNotify = true)
                        readyFile = when (val result = MediaMuxerUtil.remuxAudio(audioFile.absolutePath, muxedAudioFile.absolutePath)) {
                            is MuxResult.Success -> muxedAudioFile
                            is MuxResult.Failure -> {
                                Log.w(TAG, "remuxAudio fallback to fMP4: ${result.reason}")
                                audioFile
                            }
                        }
                        finalFileName = "${request.outputBaseName}.m4a"
                        finalMimeType = "audio/mp4"
                    } else {
                        // Preserve lossless FLAC-in-fMP4 / Dolby Atmos dec3 atoms untouched
                        readyFile = audioFile
                        finalFileName = "${request.outputBaseName}.m4a"
                        finalMimeType = "audio/mp4"
                    }
                } else {
                    val hasAudio = !option.isDirectDurl && option.audioUrls.isNotEmpty()
                    updateRunning(
                        DownloadStatus.DOWNLOADING,
                        if (hasAudio) "正在下载音视频…" else "正在下载视频…",
                        0,
                        forceNotify = true,
                    )

                    var videoError: Throwable? = null
                    var audioError: Throwable? = null

                    val videoThread = Thread({
                        try {
                            BiliApiClient.downloadToFile(option.videoUrls, videoFile) { done, total ->
                                vDone.set(done)
                                if (total > 0L) vTotal.set(total)
                                notifyDownloadProgress()
                            }
                        } catch (t: Throwable) {
                            videoError = t
                        }
                    }, "bilidl-v-$now")

                    val audioThread = if (hasAudio) {
                        Thread({
                            try {
                                BiliApiClient.downloadToFile(option.audioUrls, audioFile) { done, total ->
                                    aDone.set(done)
                                    if (total > 0L) aTotal.set(total)
                                    notifyDownloadProgress()
                                }
                            } catch (t: Throwable) {
                                audioError = t
                            }
                        }, "bilidl-a-$now")
                    } else {
                        null
                    }

                    videoThread.start()
                    audioThread?.start()
                    videoThread.join()
                    audioThread?.join()

                    videoError?.let { throw it }
                    audioError?.let { throw it }

                    readyFile = if (hasAudio && audioFile.exists() && audioFile.length() > 0L) {
                        updateRunning(DownloadStatus.MUXING, "正在封装 MP4…", 93, forceNotify = true)
                        when (val result = MediaMuxerUtil.mux(videoFile.absolutePath, audioFile.absolutePath, muxedFile.absolutePath)) {
                            is MuxResult.Success -> muxedFile
                            is MuxResult.Failure -> throw IllegalStateException(result.reason)
                        }
                    } else {
                        videoFile
                    }
                    finalFileName = "${request.outputBaseName}.mp4"
                    finalMimeType = "video/mp4"
                }

                updateRunning(DownloadStatus.MUXING, "正在导出…", 97, forceNotify = true)
                val exported = exportMediaToDownloads(
                    context = appContext,
                    source = readyFile,
                    fileName = finalFileName,
                    mimeType = finalMimeType,
                    overwriteExisting = request.overwriteExisting,
                )

                val doneRecord = currentRecord.copy(
                    status = DownloadStatus.COMPLETED,
                    progress = 100,
                    fileName = finalFileName,
                    mimeType = finalMimeType,
                    savedPath = exported.displayPath,
                    contentUri = exported.contentUri,
                    sizeBytes = exported.sizeBytes,
                    statusText = "已完成",
                    finishedAtMs = System.currentTimeMillis(),
                )
                DownloadHistoryStore.finishActive(appContext, doneRecord)
                DownloadNotifier.notifyCompleted(
                    context = appContext,
                    notificationId = notificationId,
                    title = displayTitle,
                    savedPath = exported.displayPath,
                    contentUri = exported.contentUri,
                    mimeType = finalMimeType,
                )
                postProgress(activity, onProgress, "下载完成：${exported.displayPath}", 100, true)
            } catch (t: Throwable) {
                Log.e(TAG, "download task failed", t)
                val reason = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                val failedRecord = currentRecord.copy(
                    status = DownloadStatus.FAILED,
                    progress = 0,
                    statusText = reason,
                    finishedAtMs = System.currentTimeMillis(),
                )
                DownloadHistoryStore.finishActive(appContext, failedRecord)
                DownloadNotifier.notifyFailed(
                    context = appContext,
                    notificationId = notificationId,
                    title = displayTitle,
                    reason = reason,
                )
                postProgress(activity, onProgress, "下载失败：$reason", -1, true)
            } finally {
                runCatching { if (videoFile.exists()) videoFile.delete() }
                runCatching { if (audioFile.exists()) audioFile.delete() }
                runCatching { if (muxedFile.exists()) muxedFile.delete() }
                runCatching { if (muxedAudioFile.exists()) muxedAudioFile.delete() }
            }
        }

        return EnqueueResult.Enqueued(taskId)
    }

    private fun hasRawFlacHeader(file: File): Boolean = runCatching {
        if (!file.exists() || file.length() < 4L) return false
        FileInputStream(file).use { input ->
            val magic = ByteArray(4)
            input.read(magic) == 4 &&
                magic[0] == 'f'.code.toByte() &&
                magic[1] == 'L'.code.toByte() &&
                magic[2] == 'a'.code.toByte() &&
                magic[3] == 'C'.code.toByte()
        }
    }.getOrDefault(false)

    fun saveCoverToGallery(context: Context, bytes: ByteArray, baseName: String, extension: String): Result<String> {
        val fileName = "$baseName.$extension"
        val mime = when (extension.lowercase(Locale.US)) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$SAVE_DIR")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("MediaStore 拒绝创建 $fileName")
                try {
                    (resolver.openOutputStream(uri) ?: error("无法打开输出流")).use { it.write(bytes) }
                    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                "${Environment.DIRECTORY_PICTURES}/$SAVE_DIR/$fileName"
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), SAVE_DIR)
                check(dir.isDirectory || dir.mkdirs()) { "无法创建目录 ${dir.absolutePath}" }
                val file = File(dir, fileName)
                file.writeBytes(bytes)
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mime), null)
                "${Environment.DIRECTORY_PICTURES}/$SAVE_DIR/$fileName"
            }
        }
    }

    private fun exportMediaToDownloads(
        context: Context,
        source: File,
        fileName: String,
        mimeType: String,
        overwriteExisting: Boolean,
    ): ExportedMedia {
        val finalSize = source.length()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mediaStoreResult = runCatching {
                val resolver = context.contentResolver
                val relPath = "${Environment.DIRECTORY_DOWNLOADS}/$SAVE_DIR/"
                if (overwriteExisting) {
                    runCatching {
                        resolver.delete(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                            arrayOf(fileName, relPath),
                        )
                    }
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$SAVE_DIR")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("MediaStore 拒绝创建 $fileName")
                try {
                    (resolver.openOutputStream(uri) ?: error("无法打开导出流")).use { out ->
                        FileInputStream(source).use { input ->
                            input.copyTo(out, bufferSize = 128 * 1024)
                        }
                    }
                    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                ExportedMedia(
                    displayPath = "${Environment.DIRECTORY_DOWNLOADS}/$SAVE_DIR/$fileName",
                    contentUri = uri.toString(),
                    sizeBytes = finalSize,
                )
            }
            if (mediaStoreResult.isSuccess) return mediaStoreResult.getOrThrow()
            Log.w(TAG, "MediaStore export failed, falling back to direct file copy", mediaStoreResult.exceptionOrNull())
        }

        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), SAVE_DIR)
        check(dir.isDirectory || dir.mkdirs()) { "无法创建目录 ${dir.absolutePath}" }
        val dest = File(dir, fileName)
        FileInputStream(source).use { input ->
            FileOutputStream(dest).use { output ->
                input.copyTo(output, bufferSize = 128 * 1024)
            }
        }
        MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf(mimeType), null)
        return ExportedMedia(
            displayPath = "${Environment.DIRECTORY_DOWNLOADS}/$SAVE_DIR/${dest.name}",
            contentUri = "",
            sizeBytes = finalSize,
        )
    }

    private fun postProgress(
        activity: Activity,
        onProgress: (String, Int, Boolean) -> Unit,
        msg: String,
        percent: Int,
        finished: Boolean,
    ) {
        mainHandler.post {
            if (!activity.isFinishing && !activity.isDestroyed) {
                onProgress(msg, percent, finished)
            }
        }
    }

    fun formatBytes(bytes: Long): String = when {
        bytes <= 0L -> "未知大小"
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun formatSpeed(bytesPerSec: Double): String = when {
        bytesPerSec >= 1024.0 * 1024.0 -> String.format(Locale.US, "%.2f MB/s", bytesPerSec / (1024.0 * 1024.0))
        bytesPerSec >= 1024.0 -> String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
        else -> String.format(Locale.US, "%.0f B/s", bytesPerSec)
    }
}
