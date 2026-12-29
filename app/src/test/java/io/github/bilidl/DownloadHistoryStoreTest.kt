package io.github.bilidl

import io.github.bilidl.download.DownloadHistoryStore
import io.github.bilidl.download.DownloadRecord
import io.github.bilidl.download.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadHistoryStoreTest {
    @Test
    fun activeTaskDeduplicationMatchesBvidCidQnAndCodec() {
        val rec = DownloadRecord(
            id = "task-dedup-test",
            bvid = "BV1wkU5zDEcT",
            cid = 987654321L,
            pageIndex = 1,
            title = "测试视频",
            qn = 112,
            qualityDesc = "高清 1080P+",
            codecLabel = "AVC",
            fileName = "测试视频_BV1wkU5zDEcT.mp4",
            savedPath = "",
            contentUri = "",
            sizeBytes = 10_000_000L,
            status = DownloadStatus.DOWNLOADING,
            progress = 42,
            statusText = "下载中",
            createdAtMs = 1000L,
            finishedAtMs = 0L,
        )
        DownloadHistoryStore.putActive(rec)
        assertTrue(DownloadHistoryStore.isTaskActive("BV1wkU5zDEcT", 987654321L, 112, "AVC"))
        assertTrue(DownloadHistoryStore.isTaskActive("BV1wkU5zDEcT", 987654321L, 112, "avc"))
        assertFalse(DownloadHistoryStore.isTaskActive("BV1wkU5zDEcT", 987654321L, 112, "HEVC"))
        assertTrue(DownloadHistoryStore.isVideoActive("BV1wkU5zDEcT", 987654321L))
        assertFalse(DownloadHistoryStore.isMediaActive("BV1wkU5zDEcT", 987654321L, isAudioOnly = true))

        // Audio task on the same video does not collide with video active state
        val audioRec = rec.copy(
            id = "task-audio-dedup-test",
            qn = 30251,
            qualityDesc = "Hi-Res FLAC",
            codecLabel = "音轨",
            fileName = "测试视频_BV1wkU5zDEcT.m4a",
            isAudioOnly = true,
            mimeType = "audio/mp4",
        )
        DownloadHistoryStore.putActive(audioRec)
        assertTrue(DownloadHistoryStore.isMediaActive("BV1wkU5zDEcT", 987654321L, isAudioOnly = true))
        assertTrue(DownloadHistoryStore.isTaskActive("BV1wkU5zDEcT", 987654321L, 30251, "音轨"))

        // Mark both completed (not active anymore)
        DownloadHistoryStore.putActive(rec.copy(status = DownloadStatus.COMPLETED, progress = 100))
        DownloadHistoryStore.putActive(audioRec.copy(status = DownloadStatus.COMPLETED, progress = 100))
        assertFalse(DownloadHistoryStore.isTaskActive("BV1wkU5zDEcT", 987654321L, 112, "AVC"))
        assertFalse(DownloadHistoryStore.isTaskActive("BV1wkU5zDEcT", 987654321L, 30251, "音轨"))
        assertFalse(DownloadHistoryStore.isVideoActive("BV1wkU5zDEcT", 987654321L))
        assertFalse(DownloadHistoryStore.isMediaActive("BV1wkU5zDEcT", 987654321L, isAudioOnly = true))
    }

    @Test
    fun dedupKeyNormalizesCodecCase() {
        assertEquals(
            DownloadHistoryStore.dedupKey("BV1wkU5zDEcT", 123L, 80, "hevc"),
            DownloadHistoryStore.dedupKey("BV1wkU5zDEcT", 123L, 80, "HEVC"),
        )
    }
}
