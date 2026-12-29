package io.github.bilidl.net

import io.github.bilidl.core.BvidCodec
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

data class QrLoginSession(
    val url: String,
    val qrcodeKey: String,
)

sealed interface QrPollState {
    data object WaitingScan : QrPollState
    data object ScannedPendingConfirm : QrPollState
    data object Expired : QrPollState
    data class Success(val cookieHeader: String) : QrPollState
    data class Error(val message: String) : QrPollState
}

data class NavAccountInfo(
    val isLogin: Boolean,
    val mid: Long,
    val userName: String,
    val vipLabel: String,
)

data class ParsedShareVideo(
    val bvid: String,
    val pageIndex: Int?,
    val source: String,
)

data class VideoPageInfo(
    val page: Int,
    val cid: Long,
    val part: String,
    val durationSec: Long,
)

data class VideoStatInfo(
    val view: Long,
    val danmaku: Long,
    val reply: Long,
    val favorite: Long,
    val coin: Long,
    val share: Long,
    val like: Long,
)

data class VideoViewInfo(
    val bvid: String,
    val aid: Long,
    val title: String,
    val ownerName: String,
    val ownerMid: Long,
    val tname: String,
    val pubdateSec: Long,
    val durationSec: Long,
    val picUrl: String,
    val defaultCid: Long,
    val stat: VideoStatInfo,
    val pages: List<VideoPageInfo>,
)

data class DashVideoStream(
    val qn: Int,
    val qualityDesc: String,
    val width: Int,
    val height: Int,
    val bandwidth: Long,
    val frameRate: String,
    val codecId: Int,
    val codecs: String,
    val mimeType: String,
    val urls: List<String>,
)

data class DashAudioStream(
    val id: Int,
    val label: String,
    val bandwidth: Long,
    val codecId: Int,
    val codecs: String,
    val mimeType: String,
    val urls: List<String>,
    val isMuxCompatible: Boolean,
)

data class DownloadQualityOption(
    val qn: Int,
    val description: String,
    val codecLabel: String,
    val width: Int,
    val height: Int,
    val frameRate: String,
    val videoBandwidth: Long,
    val audioBandwidth: Long,
    val estimatedBytes: Long,
    val videoUrls: List<String>,
    val audioUrls: List<String>,
    val isDirectDurl: Boolean,
    val isAudioOnly: Boolean = false,
    val isAudioMuxCompatible: Boolean = true,
    val audioCodecRaw: String = "",
)

data class PlayUrlInfo(
    val durationSec: Long,
    val allVideoStreams: List<DashVideoStream>,
    val allAudioStreams: List<DashAudioStream>,
    val downloadOptions: List<DownloadQualityOption>,
    val preferredAudioUrls: List<String> = emptyList(),
    val preferredAudioBandwidth: Long = 0L,
) {
    fun availableVideoCodecs(): List<String> {
        return allVideoStreams
            .filter { it.urls.isNotEmpty() }
            .map { BiliApiClient.videoCodecLabel(it.codecId, it.codecs) }
            .distinct()
            .sortedBy { BiliApiClient.codecLabelOrder(it) }
    }

    fun hasAudioTracks(): Boolean = allAudioStreams.any { it.urls.isNotEmpty() }

    fun availableTabs(): List<Pair<String, String>> = buildList {
        availableVideoCodecs().forEach { add(it to it) }
        if (hasAudioTracks()) add(MODE_AUDIO to "音轨")
    }

    fun resolveActiveTab(savedPref: String?): String {
        val tabs = availableTabs().map { it.first }
        if (tabs.isEmpty()) return ""
        if (!savedPref.isNullOrBlank() && savedPref in tabs) return savedPref
        return availableVideoCodecs().firstOrNull() ?: tabs.first()
    }

    fun audioDownloadOptions(): List<DownloadQualityOption> {
        return BiliApiClient.buildAudioDownloadOptions(
            audios = allAudioStreams,
            durationSec = durationSec,
        )
    }

    fun optionsForTab(tabKey: String?): List<DownloadQualityOption> {
        if (tabKey == MODE_AUDIO) return audioDownloadOptions()
        if (allVideoStreams.isEmpty()) return downloadOptions
        val targetCodec = tabKey?.takeIf { it.isNotBlank() } ?: availableVideoCodecs().firstOrNull()
        if (targetCodec.isNullOrBlank()) return downloadOptions
        val filtered = allVideoStreams.filter {
            it.urls.isNotEmpty() && BiliApiClient.videoCodecLabel(it.codecId, it.codecs) == targetCodec
        }
        if (filtered.isEmpty()) return downloadOptions
        return BiliApiClient.buildDownloadOptions(
            videos = filtered,
            audioUrls = preferredAudioUrls,
            audioBandwidth = preferredAudioBandwidth,
            durationSec = durationSec,
        )
    }

    companion object {
        const val MODE_AUDIO = "AUDIO"
    }
}

object BiliApiClient {
    const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    const val REFERER = "https://www.bilibili.com/"
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 45_000
    private val SHARE_SHORT_URL_REGEX = Regex("""https?://(?:b23\.tv|bili2233\.cn|acg\.tv)/[a-zA-Z0-9_-]+""", RegexOption.IGNORE_CASE)
    private val SHARE_VIDEO_PATH_AID_REGEX = Regex("""(?:bilibili\.com/video/|bilibili://video/|bilibili://united_video/)(?:av|AV)?([0-9]{1,15})\b""", RegexOption.IGNORE_CASE)
    private val SHARE_WORD_AV_REGEX = Regex("""(?<![a-zA-Z0-9_])(?:av|AV)([0-9]{1,15})(?![a-zA-Z0-9_])""")
    private val SHARE_PAGE_PARAM_REGEX = Regex("""[?&]p=([0-9]{1,4})\b""", RegexOption.IGNORE_CASE)

    fun parseVideoRefLocally(text: String): ParsedShareVideo? {
        val pageIndex = SHARE_PAGE_PARAM_REGEX.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        BvidCodec.findBvidInText(text)?.let { bvid ->
            return ParsedShareVideo(bvid = bvid, pageIndex = pageIndex, source = "share.bvid")
        }
        SHARE_VIDEO_PATH_AID_REGEX.find(text)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0L }?.let { aid ->
            return ParsedShareVideo(bvid = BvidCodec.aidToBvid(aid), pageIndex = pageIndex, source = "share.videoPathAid")
        }
        SHARE_WORD_AV_REGEX.find(text)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0L }?.let { aid ->
            return ParsedShareVideo(bvid = BvidCodec.aidToBvid(aid), pageIndex = pageIndex, source = "share.av")
        }
        return null
    }

    fun extractShortUrl(text: String): String? = SHARE_SHORT_URL_REGEX.find(text)?.value

    fun resolveShareText(rawText: String): ParsedShareVideo {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) throw IOException("分享内容为空")
        parseVideoRefLocally(trimmed)?.let { return it }

        var currentUrl = extractShortUrl(trimmed)
            ?: throw IOException("未在分享内容中找到 B 站视频链接或 BV 号")

        for (hop in 0 until 5) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", BROWSER_UA)
                setRequestProperty("Referer", REFERER)
            }
            try {
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")?.trim()
                if (code in 300..399 && !location.isNullOrBlank()) {
                    val nextUrl = if (location.startsWith("http", ignoreCase = true)) {
                        location
                    } else {
                        URL(URL(currentUrl), location).toString()
                    }
                    parseVideoRefLocally(nextUrl)?.let {
                        return it.copy(source = "b23.redirect")
                    }
                    currentUrl = nextUrl
                } else {
                    break
                }
            } finally {
                conn.disconnect()
            }
        }

        parseVideoRefLocally(currentUrl)?.let { return it.copy(source = "b23.final") }
        throw IOException("短链跳转后未识别到有效 BV 号（暂不支持番剧/直播/动态链接）")
    }

    fun generateQrLogin(): QrLoginSession {
        val raw = getString("https://passport.bilibili.com/x/passport-login/web/qrcode/generate", cookie = "")
        val root = JSONObject(raw)
        val code = root.optInt("code", -1)
        if (code != 0) {
            throw IOException("生成授权链接失败 ($code): ${root.optString("message")}")
        }
        val data = root.optJSONObject("data") ?: throw IOException("授权接口返回为空")
        val url = data.optString("url").trim()
        val key = data.optString("qrcode_key").trim()
        if (url.isEmpty() || key.isEmpty()) {
            throw IOException("授权参数不完整")
        }
        return QrLoginSession(url = url, qrcodeKey = key)
    }

    fun pollQrLogin(qrcodeKey: String): QrPollState {
        val encodedKey = URLEncoder.encode(qrcodeKey, "UTF-8")
        val conn = openConnection(
            url = "https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=$encodedKey",
            cookie = "",
            acceptIdentity = false,
        )
        try {
            val httpCode = conn.responseCode
            val stream = if (httpCode in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (httpCode !in 200..299) {
                return QrPollState.Error("HTTP $httpCode")
            }
            val root = JSONObject(body)
            if (root.optInt("code", -1) != 0) {
                return QrPollState.Error(root.optString("message", "轮询失败"))
            }
            val data = root.optJSONObject("data") ?: return QrPollState.Error("轮询返回数据为空")
            return when (data.optInt("code", -1)) {
                86101 -> QrPollState.WaitingScan
                86090 -> QrPollState.ScannedPendingConfirm
                86038 -> QrPollState.Expired
                0 -> {
                    val setCookies = conn.headerFields.entries
                        .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
                        .flatMap { it.value.orEmpty() }
                    val cookieHeader = extractAuthCookies(setCookies, data.optString("url"))
                    if (cookieHeader.contains("SESSDATA=")) {
                        QrPollState.Success(cookieHeader)
                    } else {
                        QrPollState.Error("授权成功但未获取到 SESSDATA")
                    }
                }
                else -> QrPollState.Error(data.optString("message", "未知授权状态"))
            }
        } finally {
            conn.disconnect()
        }
    }

    internal fun extractAuthCookies(setCookieHeaders: List<String>, crossDomainUrl: String?): String {
        val map = LinkedHashMap<String, String>()
        for (header in setCookieHeaders) {
            val pair = header.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val name = pair.substring(0, eq).trim()
            val value = pair.substring(eq + 1).trim()
            if (name.isNotBlank() && value.isNotBlank()) {
                map[name] = value
            }
        }
        val query = crossDomainUrl?.substringAfter('?', "")?.takeIf { it.isNotBlank() }.orEmpty()
        if (query.isNotBlank()) {
            val allowedFromUrl = setOf("SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5", "sid")
            query.split('&').forEach { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) return@forEach
                val key = part.substring(0, eq).trim()
                if (key !in allowedFromUrl) return@forEach
                val rawVal = part.substring(eq + 1).trim()
                val decoded = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
                if (decoded.isNotBlank() && !map.containsKey(key)) {
                    map[key] = decoded
                }
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun fetchNavAccountInfo(cookie: String): NavAccountInfo {
        if (cookie.isBlank()) {
            return NavAccountInfo(isLogin = false, mid = 0L, userName = "", vipLabel = "")
        }
        val raw = getString("https://api.bilibili.com/x/web-interface/nav", cookie)
        val root = JSONObject(raw)
        val data = root.optJSONObject("data")
            ?: return NavAccountInfo(isLogin = false, mid = 0L, userName = "", vipLabel = "")
        val isLogin = data.optBoolean("isLogin", false)
        if (!isLogin) {
            return NavAccountInfo(isLogin = false, mid = 0L, userName = "", vipLabel = "")
        }
        val vipStatus = data.optInt("vipStatus", 0)
        val vipLabel = data.optJSONObject("vip_label")?.optString("text").orEmpty().ifBlank {
            if (vipStatus == 1) "大会员" else "普通用户"
        }
        return NavAccountInfo(
            isLogin = true,
            mid = data.optLong("mid", 0L),
            userName = data.optString("uname"),
            vipLabel = vipLabel,
        )
    }

    private val FALLBACK_QUALITY_NAMES = mapOf(
        127 to "8K 超高清",
        126 to "杜比视界",
        125 to "HDR 真彩",
        120 to "4K 超清",
        116 to "1080P 60帧",
        112 to "1080P 高码率",
        80 to "高清 1080P",
        74 to "720P 60帧",
        64 to "高清 720P",
        32 to "清晰 480P",
        16 to "流畅 360P",
    )

    fun originalCoverUrl(rawPic: String): String {
        val bare = rawPic.trim().substringBefore('@')
        return when {
            bare.startsWith("//") -> "https:$bare"
            bare.startsWith("http://") -> "https://" + bare.removePrefix("http://")
            else -> bare
        }
    }

    fun coverExtensionOf(url: String): String {
        val ext = url.substringBefore('?').substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "jpg"
            "png" -> "png"
            "webp" -> "webp"
            "gif" -> "gif"
            else -> "jpg"
        }
    }

    fun videoCodecLabel(codecId: Int, codecs: String): String = when {
        codecId == 7 || codecs.startsWith("avc", ignoreCase = true) -> "AVC"
        codecId == 12 || codecs.startsWith("hev", ignoreCase = true) || codecs.startsWith("hvc", ignoreCase = true) -> "HEVC"
        codecId == 13 || codecs.startsWith("av01", ignoreCase = true) -> "AV1"
        codecs.isNotBlank() -> codecs.substringBefore('.')
        else -> "ID $codecId"
    }

    fun codecLabelOrder(label: String): Int = when (label.uppercase()) {
        "AVC" -> 0
        "HEVC" -> 1
        "AV1" -> 2
        else -> 3
    }

    fun buildDownloadOptions(
        videos: List<DashVideoStream>,
        audioUrls: List<String>,
        audioBandwidth: Long,
        durationSec: Long,
    ): List<DownloadQualityOption> {
        return videos
            .filter { it.urls.isNotEmpty() }
            .groupBy { it.qn }
            .entries
            .sortedByDescending { it.key }
            .mapNotNull { (_, candidates) ->
                val chosen = candidates.minWithOrNull(
                    compareBy<DashVideoStream> { codecPriority(it.codecId, it.codecs) }
                        .thenByDescending { it.bandwidth },
                ) ?: return@mapNotNull null
                val estBytes = if (durationSec > 0L) {
                    ((chosen.bandwidth + audioBandwidth) * durationSec) / 8L
                } else 0L
                DownloadQualityOption(
                    qn = chosen.qn,
                    description = chosen.qualityDesc,
                    codecLabel = videoCodecLabel(chosen.codecId, chosen.codecs),
                    width = chosen.width,
                    height = chosen.height,
                    frameRate = chosen.frameRate,
                    videoBandwidth = chosen.bandwidth,
                    audioBandwidth = audioBandwidth,
                    estimatedBytes = estBytes,
                    videoUrls = chosen.urls,
                    audioUrls = audioUrls,
                    isDirectDurl = false,
                )
            }
    }

    const val AUDIO_CODEC_LABEL = "音轨"

    fun audioLabel(id: Int, codecs: String, category: String): String = when (category) {
        "flac" -> "Hi-Res FLAC"
        "dolby" -> "杜比全景声"
        else -> when (id) {
            30280 -> "AAC 192K"
            30232 -> "AAC 132K"
            30216 -> "AAC 64K"
            30250 -> "杜比全景声"
            30251 -> "Hi-Res FLAC"
            else -> if (codecs.isNotBlank()) codecs.substringBefore('.') else "音频 $id"
        }
    }

    fun buildAudioDownloadOptions(
        audios: List<DashAudioStream>,
        durationSec: Long,
    ): List<DownloadQualityOption> {
        return audios
            .filter { it.urls.isNotEmpty() }
            .groupBy { "${it.id}_${it.codecs.lowercase()}" }
            .values
            .mapNotNull { candidates -> candidates.maxByOrNull { it.bandwidth } }
            .sortedWith(
                compareByDescending<DashAudioStream> { audioTier(it) }
                    .thenByDescending { it.bandwidth }
                    .thenByDescending { it.id },
            )
            .map { audio ->
                val estBytes = if (durationSec > 0L && audio.bandwidth > 0L) {
                    (audio.bandwidth * durationSec) / 8L
                } else 0L
                DownloadQualityOption(
                    qn = audio.id,
                    description = audio.label,
                    codecLabel = AUDIO_CODEC_LABEL,
                    width = 0,
                    height = 0,
                    frameRate = "",
                    videoBandwidth = 0L,
                    audioBandwidth = audio.bandwidth,
                    estimatedBytes = estBytes,
                    videoUrls = emptyList(),
                    audioUrls = audio.urls,
                    isDirectDurl = false,
                    isAudioOnly = true,
                    isAudioMuxCompatible = audio.isMuxCompatible,
                    audioCodecRaw = audio.codecs,
                )
            }
    }

    private fun audioTier(audio: DashAudioStream): Int = when {
        audio.id == 30251 || audio.label.contains("FLAC", ignoreCase = true) -> 3
        audio.id == 30250 || audio.label.contains("杜比") -> 2
        else -> 1
    }

    fun fetchViewInfo(bvid: String, cookie: String): VideoViewInfo {
        val url = "https://api.bilibili.com/x/web-interface/view?bvid=$bvid"
        val raw = getString(url, cookie)
        val root = JSONObject(raw)
        val code = root.optInt("code", -1)
        if (code != 0) {
            val msg = root.optString("message", "获取视频信息失败")
            throw IOException("view 接口错误 ($code): $msg")
        }
        val data = root.optJSONObject("data") ?: throw IOException("view 返回数据为空")
        val realBvid = data.optString("bvid").ifBlank { bvid }
        val owner = data.optJSONObject("owner")
        val statObj = data.optJSONObject("stat")
        val pagesArr = data.optJSONArray("pages")
        val pages = buildList {
            if (pagesArr != null) {
                for (i in 0 until pagesArr.length()) {
                    val p = pagesArr.optJSONObject(i) ?: continue
                    val pCid = p.optLong("cid", 0L)
                    if (pCid > 0L) {
                        add(
                            VideoPageInfo(
                                page = p.optInt("page", i + 1),
                                cid = pCid,
                                part = p.optString("part").ifBlank { "P${i + 1}" },
                                durationSec = p.optLong("duration", 0L),
                            ),
                        )
                    }
                }
            }
        }
        val defaultCid = data.optLong("cid", 0L).takeIf { it > 0L }
            ?: pages.firstOrNull()?.cid
            ?: throw IOException("未找到有效 cid ($realBvid)")

        return VideoViewInfo(
            bvid = realBvid,
            aid = data.optLong("aid", 0L),
            title = data.optString("title"),
            ownerName = owner?.optString("name").orEmpty(),
            ownerMid = owner?.optLong("mid", 0L) ?: 0L,
            tname = data.optString("tname"),
            pubdateSec = data.optLong("pubdate", 0L),
            durationSec = data.optLong("duration", 0L),
            picUrl = originalCoverUrl(data.optString("pic")),
            defaultCid = defaultCid,
            stat = VideoStatInfo(
                view = statObj?.optLong("view", 0L) ?: 0L,
                danmaku = statObj?.optLong("danmaku", 0L) ?: 0L,
                reply = statObj?.optLong("reply", 0L) ?: 0L,
                favorite = statObj?.optLong("favorite", 0L) ?: 0L,
                coin = statObj?.optLong("coin", 0L) ?: 0L,
                share = statObj?.optLong("share", 0L) ?: 0L,
                like = statObj?.optLong("like", 0L) ?: 0L,
            ),
            pages = pages,
        )
    }

    fun fetchPlayUrl(
        bvid: String,
        cid: Long,
        cookie: String,
        fallbackDurationSec: Long = 0L,
    ): PlayUrlInfo {
        val url = "https://api.bilibili.com/x/player/playurl?bvid=$bvid&cid=$cid&platform=web&qn=127&fnval=4048&fourk=1"
        val raw = getString(url, cookie)
        val root = JSONObject(raw)
        val code = root.optInt("code", -1)
        if (code != 0) {
            val msg = root.optString("message", "获取播放流失败")
            throw IOException("playurl 接口错误 ($code): $msg")
        }
        val data = root.optJSONObject("data") ?: throw IOException("playurl 返回数据为空")
        val qnDescMap = parseQualityDescriptions(data)
        val timelengthMs = data.optLong("timelength", 0L)
        val dash = data.optJSONObject("dash")
        val durationSec = dash?.optLong("duration", 0L)?.takeIf { it > 0L }
            ?: (timelengthMs / 1000L).takeIf { it > 0L }
            ?: fallbackDurationSec

        if (dash != null) {
            val allVideos = parseDashVideos(dash.optJSONArray("video"), qnDescMap)
            val allAudios = buildList {
                addAll(parseDashAudios(dash.optJSONArray("audio"), category = "aac"))
                dash.optJSONObject("dolby")?.optJSONArray("audio")?.let {
                    addAll(parseDashAudios(it, category = "dolby"))
                }
                dash.optJSONObject("flac")?.let { flacObj ->
                    flacObj.optJSONObject("audio")?.let { singleAudio ->
                        parseSingleDashAudio(singleAudio, category = "flac")?.let { add(it) }
                    }
                    flacObj.optJSONArray("audio")?.let { arr ->
                        addAll(parseDashAudios(arr, category = "flac"))
                    }
                }
            }.sortedByDescending { it.bandwidth }

            // Prefer highest-bitrate MP4/AAC audio for MediaMuxer compatibility
            val bestAudio = allAudios
                .filter { it.isMuxCompatible && it.urls.isNotEmpty() }
                .maxByOrNull { it.bandwidth }
                ?: allAudios.firstOrNull { it.urls.isNotEmpty() }

            val audioUrls = bestAudio?.urls.orEmpty()
            val audioBw = bestAudio?.bandwidth ?: 0L

            // Group by quality (qn), preferring AVC (7) > HEVC (12) > AV1 (13) > others
            val options = buildDownloadOptions(
                videos = allVideos,
                audioUrls = audioUrls,
                audioBandwidth = audioBw,
                durationSec = durationSec,
            )

            if (options.isEmpty()) {
                throw IOException("未解析到可用 DASH 视频流")
            }

            return PlayUrlInfo(
                durationSec = durationSec,
                allVideoStreams = allVideos.sortedWith(
                    compareByDescending<DashVideoStream> { it.qn }
                        .thenBy { codecPriority(it.codecId, it.codecs) }
                        .thenByDescending { it.bandwidth },
                ),
                allAudioStreams = allAudios,
                downloadOptions = options,
                preferredAudioUrls = audioUrls,
                preferredAudioBandwidth = audioBw,
            )
        }

        // Fallback for non-DASH videos (durl)
        val durlArr = data.optJSONArray("durl")
        if (durlArr != null && durlArr.length() > 0) {
            val first = durlArr.getJSONObject(0)
            val urls = collectUrls(first, primaryKeys = listOf("url"), backupKeys = listOf("backup_url", "backupUrl"))
            if (urls.isNotEmpty()) {
                val qn = data.optInt("quality", 0)
                val desc = qnDescMap[qn] ?: FALLBACK_QUALITY_NAMES[qn] ?: "直链画质 $qn"
                val size = first.optLong("size", 0L)
                val option = DownloadQualityOption(
                    qn = qn,
                    description = desc,
                    codecLabel = "MP4直链",
                    width = 0,
                    height = 0,
                    frameRate = "",
                    videoBandwidth = 0L,
                    audioBandwidth = 0L,
                    estimatedBytes = size,
                    videoUrls = urls,
                    audioUrls = emptyList(),
                    isDirectDurl = true,
                )
                return PlayUrlInfo(
                    durationSec = durationSec,
                    allVideoStreams = emptyList(),
                    allAudioStreams = emptyList(),
                    downloadOptions = listOf(option),
                )
            }
        }

        throw IOException("接口未返回 DASH 或直链视频流")
    }

    fun downloadBytes(url: String, maxBytes: Int = 20 * 1024 * 1024, cookie: String = ""): ByteArray {
        val conn = openConnection(url, cookie = cookie, acceptIdentity = false)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val contentLength = conn.contentLengthLong
            if (contentLength > maxBytes) throw IOException("文件过大 ($contentLength bytes)")
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    if (out.size() + read > maxBytes) throw IOException("超出最大允许体积")
                    out.write(buf, 0, read)
                }
                return out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }

    fun downloadToFile(
        urls: List<String>,
        dest: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) {
        if (urls.isEmpty()) throw IOException("下载地址列表为空")
        var lastError: Throwable? = null
        for ((index, urlStr) in urls.withIndex()) {
            try {
                downloadSingleUrl(urlStr, dest, onProgress)
                return
            } catch (t: Throwable) {
                lastError = t
                runCatching { if (dest.exists()) dest.delete() }
                if (index == urls.lastIndex) break
            }
        }
        throw IOException("所有节点均下载失败: ${lastError?.message ?: "未知错误"}", lastError)
    }

    private fun downloadSingleUrl(
        urlStr: String,
        dest: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) {
        val conn = openConnection(urlStr, cookie = "", acceptIdentity = true)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("CDN 返回 HTTP $code")
            }
            val total = conn.contentLengthLong
            dest.parentFile?.mkdirs()
            conn.inputStream.buffered(128 * 1024).use { input ->
                FileOutputStream(dest).buffered(128 * 1024).use { output ->
                    val buf = ByteArray(128 * 1024)
                    var downloaded = 0L
                    var lastNotifyAt = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastNotifyAt >= 120L) {
                            lastNotifyAt = now
                            onProgress(downloaded, total)
                        }
                    }
                    output.flush()
                    onProgress(downloaded, if (total > 0L) total else downloaded)
                }
            }
            if (!dest.exists() || dest.length() == 0L) {
                throw IOException("下载文件为空")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun getString(url: String, cookie: String): String {
        val conn = openConnection(url, cookie = cookie, acceptIdentity = false)
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IOException("HTTP $code${if (body.isNotBlank()) ": ${body.take(120)}" else ""}")
            }
            return body
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnection(url: String, cookie: String, acceptIdentity: Boolean): HttpURLConnection {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("Referer", REFERER)
            if (acceptIdentity) {
                setRequestProperty("Accept-Encoding", "identity")
            }
            if (cookie.isNotBlank()) {
                setRequestProperty("Cookie", cookie)
            }
        }
        return conn
    }

    private fun parseQualityDescriptions(data: JSONObject): Map<Int, String> {
        val map = mutableMapOf<Int, String>()
        val qns = data.optJSONArray("accept_quality")
        val descs = data.optJSONArray("accept_description")
        if (qns != null && descs != null) {
            val count = minOf(qns.length(), descs.length())
            for (i in 0 until count) {
                map[qns.optInt(i)] = descs.optString(i)
            }
        }
        return map
    }

    private fun parseDashVideos(arr: JSONArray?, qnDescMap: Map<Int, String>): List<DashVideoStream> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val urls = collectUrls(obj)
                if (urls.isEmpty()) continue
                val qn = obj.optInt("id", 0)
                val desc = qnDescMap[qn] ?: FALLBACK_QUALITY_NAMES[qn] ?: "画质 $qn"
                add(
                    DashVideoStream(
                        qn = qn,
                        qualityDesc = desc,
                        width = obj.optInt("width", 0),
                        height = obj.optInt("height", 0),
                        bandwidth = obj.optLong("bandwidth", 0L),
                        frameRate = obj.optString("frameRate").ifBlank { obj.optString("frame_rate") },
                        codecId = obj.optInt("codecid", 0),
                        codecs = obj.optString("codecs"),
                        mimeType = obj.optString("mimeType").ifBlank { obj.optString("mime_type") },
                        urls = urls,
                    ),
                )
            }
        }
    }

    private fun parseDashAudios(arr: JSONArray?, category: String): List<DashAudioStream> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                parseSingleDashAudio(obj, category)?.let { add(it) }
            }
        }
    }

    private fun parseSingleDashAudio(obj: JSONObject, category: String): DashAudioStream? {
        val urls = collectUrls(obj)
        if (urls.isEmpty()) return null
        val id = obj.optInt("id", 0)
        val codecs = obj.optString("codecs")
        val mimeType = obj.optString("mimeType").ifBlank { obj.optString("mime_type") }
        val isMuxCompatible = category == "aac" && (
            codecs.startsWith("mp4a", ignoreCase = true) ||
                mimeType.equals("audio/mp4", ignoreCase = true) ||
                codecs.isBlank()
            )
        return DashAudioStream(
            id = id,
            label = audioLabel(id, codecs, category),
            bandwidth = obj.optLong("bandwidth", 0L),
            codecId = obj.optInt("codecid", 0),
            codecs = codecs,
            mimeType = mimeType,
            urls = urls,
            isMuxCompatible = isMuxCompatible,
        )
    }

    private fun collectUrls(
        obj: JSONObject,
        primaryKeys: List<String> = listOf("baseUrl", "base_url"),
        backupKeys: List<String> = listOf("backupUrl", "backup_url"),
    ): List<String> {
        val result = LinkedHashSet<String>()
        for (k in primaryKeys) {
            obj.optString(k).trim().takeIf { it.startsWith("http") }?.let { result.add(it) }
        }
        for (k in backupKeys) {
            val arr = obj.optJSONArray(k) ?: continue
            for (i in 0 until arr.length()) {
                arr.optString(i).trim().takeIf { it.startsWith("http") }?.let { result.add(it) }
            }
        }
        return result.toList()
    }

    private fun codecPriority(codecId: Int, codecs: String): Int = when {
        codecId == 7 || codecs.startsWith("avc", ignoreCase = true) -> 0
        codecId == 12 || codecs.startsWith("hev", ignoreCase = true) || codecs.startsWith("hvc", ignoreCase = true) -> 1
        codecId == 13 || codecs.startsWith("av01", ignoreCase = true) -> 2
        else -> 3
    }
}
