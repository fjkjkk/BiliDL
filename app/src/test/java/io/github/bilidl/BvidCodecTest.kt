package io.github.bilidl

import io.github.bilidl.core.BvidCodec
import io.github.bilidl.net.BiliApiClient
import io.github.bilidl.net.DashVideoStream
import io.github.bilidl.net.PlayUrlInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BvidCodecTest {
    @Test
    fun aidToBvidMatchesKnownBilibiliVideos() {
        assertEquals("BV1xx411c7mD", BvidCodec.aidToBvid(2L))
        assertEquals("BV17x411w7KC", BvidCodec.aidToBvid(170001L))
        assertEquals("BV1Q541167Qg", BvidCodec.aidToBvid(455017605L))
    }

    @Test
    fun sanitizeTitleAndBuildOutputBaseName() {
        assertEquals(
            "测试_视频_标题_BV1wkU5zDEcT",
            BvidCodec.buildOutputBaseName("  测试/视频:标题*?  ", "BV1wkU5zDEcT"),
        )
        assertEquals(
            "多P测试_P2_BV1wkU5zDEcT",
            BvidCodec.buildOutputBaseName("多P测试", "BV1wkU5zDEcT", pageIndex = 2, totalPages = 5),
        )
        assertEquals(
            "BV1wkU5zDEcT",
            BvidCodec.buildOutputBaseName("   ", "BV1wkU5zDEcT"),
        )
    }

    @Test
    fun normalizeBvidValidatesLengthAndPrefix() {
        assertEquals("BV1wkU5zDEcT", BvidCodec.normalizeBvid("bv1wkU5zDEcT"))
        assertNull(BvidCodec.normalizeBvid("av2"))
        assertNull(BvidCodec.normalizeBvid("BV1short"))
    }

    @Test
    fun playUrlCodecSelectionFiltersAndOrdersCorrectly() {
        val streams = listOf(
            DashVideoStream(80, "高清 1080P", 1920, 1080, 4_000_000L, "30", 7, "avc1.640028", "video/mp4", listOf("https://v/avc80")),
            DashVideoStream(80, "高清 1080P", 1920, 1080, 2_200_000L, "30", 12, "hev1.1.6.L120.90", "video/mp4", listOf("https://v/hevc80")),
            DashVideoStream(80, "高清 1080P", 1920, 1080, 1_800_000L, "30", 13, "av01.0.08M.08", "video/mp4", listOf("https://v/av180")),
            DashVideoStream(120, "4K 超清", 3840, 2160, 8_000_000L, "60", 12, "hev1.1.6.L150.90", "video/mp4", listOf("https://v/hevc120")),
        )
        val autoOptions = BiliApiClient.buildDownloadOptions(streams, listOf("https://a/192"), 192_000L, 60L)
        val info = PlayUrlInfo(
            durationSec = 60L,
            allVideoStreams = streams,
            allAudioStreams = emptyList(),
            downloadOptions = autoOptions,
            preferredAudioUrls = listOf("https://a/192"),
            preferredAudioBandwidth = 192_000L,
        )

        assertEquals(listOf("AVC", "HEVC", "AV1"), info.availableVideoCodecs())
        // AUTO picks HEVC for 4K (only codec) and AVC for 1080P (priority AVC > HEVC > AV1)
        assertEquals(listOf(120 to "HEVC", 80 to "AVC"), info.optionsForCodec(PlayUrlInfo.CODEC_AUTO).map { it.qn to it.codecLabel })
        // Explicit HEVC picks both 4K and 1080P in HEVC
        assertEquals(listOf(120 to "HEVC", 80 to "HEVC"), info.optionsForCodec("HEVC").map { it.qn to it.codecLabel })
        // Explicit AV1 picks only 1080P AV1
        assertEquals(listOf(80 to "AV1"), info.optionsForCodec("AV1").map { it.qn to it.codecLabel })
    }
}
