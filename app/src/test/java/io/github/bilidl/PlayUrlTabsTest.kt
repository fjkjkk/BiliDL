package io.github.bilidl

import io.github.bilidl.net.BiliApiClient
import io.github.bilidl.net.DashAudioStream
import io.github.bilidl.net.DashVideoStream
import io.github.bilidl.net.PlayUrlInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayUrlTabsTest {
    private fun samplePlayUrl(): PlayUrlInfo {
        val videos = listOf(
            DashVideoStream(80, "高清 1080P", 1920, 1080, 2_000_000L, "30", 7, "avc1.640032", "video/mp4", listOf("https://v/avc")),
            DashVideoStream(80, "高清 1080P", 1920, 1080, 1_500_000L, "30", 12, "hev1.1.6.L120.90", "video/mp4", listOf("https://v/hevc")),
            DashVideoStream(80, "高清 1080P", 1920, 1080, 1_200_000L, "30", 13, "av01.0.08M.08", "video/mp4", listOf("https://v/av1")),
        )
        val audios = listOf(
            DashAudioStream(30216, "AAC 64K", 64_000L, 0, "mp4a.40.2", "audio/mp4", listOf("https://a/64"), isMuxCompatible = true),
            DashAudioStream(30280, "AAC 192K", 192_000L, 0, "mp4a.40.2", "audio/mp4", listOf("https://a/192"), isMuxCompatible = true),
            DashAudioStream(30250, "杜比全景声", 384_000L, 0, "ec-3", "audio/mp4", listOf("https://a/dolby"), isMuxCompatible = false),
            DashAudioStream(30251, "Hi-Res FLAC", 1_600_000L, 0, "fLaC", "audio/mp4", listOf("https://a/flac"), isMuxCompatible = false),
            DashAudioStream(30232, "AAC 132K", 132_000L, 0, "mp4a.40.2", "audio/mp4", listOf("https://a/132"), isMuxCompatible = true),
        )
        return PlayUrlInfo(
            durationSec = 100L,
            allVideoStreams = videos,
            allAudioStreams = audios,
            downloadOptions = BiliApiClient.buildDownloadOptions(videos, listOf("https://a/192"), 192_000L, 100L),
            preferredAudioUrls = listOf("https://a/192"),
            preferredAudioBandwidth = 192_000L,
        )
    }

    @Test
    fun availableTabsReplacesAutoWithAudio() {
        val info = samplePlayUrl()
        val tabs = info.availableTabs()
        assertEquals(
            listOf("AVC" to "AVC", "HEVC" to "HEVC", "AV1" to "AV1", PlayUrlInfo.MODE_AUDIO to "音轨"),
            tabs,
        )
        assertFalse(tabs.any { it.first == "AUTO" || it.second == "自动" })
    }

    @Test
    fun resolveActiveTabMigratesLegacyAutoToFirstVideoCodec() {
        val info = samplePlayUrl()
        assertEquals("AVC", info.resolveActiveTab("AUTO"))
        assertEquals("AVC", info.resolveActiveTab(null))
        assertEquals("HEVC", info.resolveActiveTab("HEVC"))
        assertEquals(PlayUrlInfo.MODE_AUDIO, info.resolveActiveTab(PlayUrlInfo.MODE_AUDIO))
    }

    @Test
    fun audioTabListsAllSpecsInExpectedTierOrder() {
        val info = samplePlayUrl()
        val audioOptions = info.optionsForTab(PlayUrlInfo.MODE_AUDIO)
        assertEquals(
            listOf("Hi-Res FLAC", "杜比全景声", "AAC 192K", "AAC 132K", "AAC 64K"),
            audioOptions.map { it.description },
        )
        assertTrue(audioOptions.all { it.isAudioOnly && it.codecLabel == BiliApiClient.AUDIO_CODEC_LABEL })
        assertFalse(audioOptions[0].isAudioMuxCompatible)
        assertFalse(audioOptions[1].isAudioMuxCompatible)
        assertTrue(audioOptions[2].isAudioMuxCompatible)
        assertEquals((1_600_000L * 100L) / 8L, audioOptions[0].estimatedBytes)
    }
}
