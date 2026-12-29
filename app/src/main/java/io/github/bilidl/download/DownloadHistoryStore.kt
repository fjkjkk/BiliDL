package io.github.bilidl.download

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    MUXING,
    COMPLETED,
    FAILED,
}

data class DownloadRecord(
    val id: String,
    val bvid: String,
    val cid: Long,
    val pageIndex: Int,
    val title: String,
    val qn: Int,
    val qualityDesc: String,
    val codecLabel: String,
    val fileName: String,
    val savedPath: String,
    val contentUri: String,
    val sizeBytes: Long,
    val status: DownloadStatus,
    val progress: Int,
    val statusText: String,
    val createdAtMs: Long,
    val finishedAtMs: Long,
    val isAudioOnly: Boolean = false,
    val mimeType: String = "video/mp4",
) {
    val isActive: Boolean
        get() = status == DownloadStatus.QUEUED ||
            status == DownloadStatus.DOWNLOADING ||
            status == DownloadStatus.MUXING

    fun taskDedupKey(): String = DownloadHistoryStore.dedupKey(bvid, cid, qn, codecLabel)
}

object DownloadHistoryStore {
    private const val PREFS_NAME = "bilidl_download_history"
    private const val KEY_RECORDS = "records_v1"
    private const val MAX_PERSISTED_RECORDS = 100

    private val lock = Any()
    private val activeTasks = ConcurrentHashMap<String, DownloadRecord>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun dedupKey(bvid: String, cid: Long, qn: Int, codecLabel: String): String =
        "${bvid.trim()}_${cid}_${qn}_${codecLabel.uppercase()}"

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        listeners.forEach { runCatching { it.invoke() } }
    }

    fun isTaskActive(bvid: String, cid: Long, qn: Int, codecLabel: String): Boolean {
        val key = dedupKey(bvid, cid, qn, codecLabel)
        return activeTasks.values.any { it.isActive && it.taskDedupKey() == key }
    }

    fun isMediaActive(bvid: String, cid: Long, isAudioOnly: Boolean): Boolean {
        return activeTasks.values.any { it.isActive && it.bvid == bvid && it.cid == cid && it.isAudioOnly == isAudioOnly }
    }

    fun isVideoActive(bvid: String, cid: Long): Boolean {
        return isMediaActive(bvid, cid, isAudioOnly = false)
    }

    fun putActive(record: DownloadRecord) {
        activeTasks[record.id] = record
        notifyListeners()
    }

    fun finishActive(context: Context, record: DownloadRecord) {
        activeTasks.remove(record.id)
        synchronized(lock) {
            val persisted = readPersisted(context).toMutableList()
            // Deduplicate exact same completed file entry so history stays clean
            if (record.status == DownloadStatus.COMPLETED) {
                persisted.removeAll {
                    it.status == DownloadStatus.COMPLETED &&
                        it.bvid == record.bvid &&
                        it.cid == record.cid &&
                        it.qn == record.qn &&
                        it.codecLabel.equals(record.codecLabel, ignoreCase = true)
                }
            }
            persisted.add(0, record)
            val trimmed = persisted.take(MAX_PERSISTED_RECORDS)
            writePersisted(context, trimmed)
        }
        notifyListeners()
    }

    fun getAllRecords(context: Context): List<DownloadRecord> {
        val active = activeTasks.values.sortedByDescending { it.createdAtMs }
        val activeIds = active.map { it.id }.toSet()
        val persisted = synchronized(lock) { readPersisted(context) }
            .filterNot { it.id in activeIds }
        return active + persisted
    }

    fun findCompletedForVideo(
        context: Context,
        bvid: String,
        cid: Long,
        isAudioOnly: Boolean? = null,
    ): List<DownloadRecord> {
        return synchronized(lock) { readPersisted(context) }
            .filter {
                it.status == DownloadStatus.COMPLETED &&
                    it.bvid == bvid &&
                    it.cid == cid &&
                    (isAudioOnly == null || it.isAudioOnly == isAudioOnly)
            }
    }

    fun findCompletedExact(
        context: Context,
        bvid: String,
        cid: Long,
        qn: Int,
        codecLabel: String,
    ): DownloadRecord? {
        return findCompletedForVideo(context, bvid, cid).firstOrNull {
            it.qn == qn && it.codecLabel.equals(codecLabel, ignoreCase = true)
        }
    }

    fun removeRecord(context: Context, id: String) {
        synchronized(lock) {
            val next = readPersisted(context).filterNot { it.id == id }
            writePersisted(context, next)
        }
        notifyListeners()
    }

    fun clearFinishedHistory(context: Context) {
        synchronized(lock) {
            writePersisted(context, emptyList())
        }
        notifyListeners()
    }

    internal fun serializeRecords(records: List<DownloadRecord>): String {
        val arr = JSONArray()
        records.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("bvid", r.bvid)
                    put("cid", r.cid)
                    put("pageIndex", r.pageIndex)
                    put("title", r.title)
                    put("qn", r.qn)
                    put("qualityDesc", r.qualityDesc)
                    put("codecLabel", r.codecLabel)
                    put("fileName", r.fileName)
                    put("savedPath", r.savedPath)
                    put("contentUri", r.contentUri)
                    put("sizeBytes", r.sizeBytes)
                    put("status", r.status.name)
                    put("progress", r.progress)
                    put("statusText", r.statusText)
                    put("createdAtMs", r.createdAtMs)
                    put("finishedAtMs", r.finishedAtMs)
                    put("isAudioOnly", r.isAudioOnly)
                    put("mimeType", r.mimeType)
                },
            )
        }
        return arr.toString()
    }

    internal fun deserializeRecords(raw: String?): List<DownloadRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val status = runCatching {
                        DownloadStatus.valueOf(o.optString("status", DownloadStatus.COMPLETED.name))
                    }.getOrDefault(DownloadStatus.COMPLETED)
                    val isAudioOnly = o.optBoolean("isAudioOnly", false)
                    val defaultMime = if (isAudioOnly) "audio/mp4" else "video/mp4"
                    add(
                        DownloadRecord(
                            id = o.optString("id"),
                            bvid = o.optString("bvid"),
                            cid = o.optLong("cid", 0L),
                            pageIndex = o.optInt("pageIndex", 1),
                            title = o.optString("title"),
                            qn = o.optInt("qn", 0),
                            qualityDesc = o.optString("qualityDesc"),
                            codecLabel = o.optString("codecLabel"),
                            fileName = o.optString("fileName"),
                            savedPath = o.optString("savedPath"),
                            contentUri = o.optString("contentUri"),
                            sizeBytes = o.optLong("sizeBytes", 0L),
                            status = status,
                            progress = o.optInt("progress", 0),
                            statusText = o.optString("statusText"),
                            createdAtMs = o.optLong("createdAtMs", 0L),
                            finishedAtMs = o.optLong("finishedAtMs", 0L),
                            isAudioOnly = isAudioOnly,
                            mimeType = o.optString("mimeType").ifBlank { defaultMime },
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun readPersisted(context: Context): List<DownloadRecord> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_RECORDS, null)
        return deserializeRecords(raw)
    }

    private fun writePersisted(context: Context, records: List<DownloadRecord>) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RECORDS, serializeRecords(records))
            .apply()
    }
}
