package io.github.bilidl.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.bilidl.core.AccountCookieSnapshot
import io.github.bilidl.core.BvidCodec
import io.github.bilidl.core.HostAccountCookies
import io.github.bilidl.core.VideoIdentityResolver
import io.github.bilidl.download.DownloadHistoryStore
import io.github.bilidl.download.DownloadRecord
import io.github.bilidl.download.DownloadRequest
import io.github.bilidl.download.DownloadStatus
import io.github.bilidl.download.EnqueueResult
import io.github.bilidl.download.VideoDownloadManager
import io.github.bilidl.net.BiliApiClient
import io.github.bilidl.net.DownloadQualityOption
import io.github.bilidl.net.PlayUrlInfo
import io.github.bilidl.net.VideoPageInfo
import io.github.bilidl.net.VideoViewInfo
import io.github.bilidl.security.SecureSessionStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BiliDialogs {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val BG_COLOR = Color.rgb(36, 36, 38)
    private val CARD_COLOR = Color.rgb(50, 50, 54)
    private val ACCENT_PINK = Color.rgb(251, 114, 153)
    private val TEXT_PRIMARY = Color.rgb(242, 242, 245)
    private val TEXT_SECONDARY = Color.rgb(175, 175, 182)
    private const val PREVIEW_MAX_WIDTH = 1080
    private const val PREFS_NAME = "bilidl_prefs"
    private const val KEY_PREFERRED_CODEC = "preferred_codec"

    fun showStats(activity: Activity) {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(sectionTitle(activity, "视频数据", 21f))

        val resolved = VideoIdentityResolver.resolve(activity)
        if (resolved == null) {
            root.addView(infoLine(activity, "状态", "未识别到当前视频 BVID，请退出重进视频页后再试"))
            showBottomDialog(activity, root, 0.45f)
            return
        }

        val statusLine = infoLine(activity, "状态", "正在拉取 ${resolved.bvid} 数据与封面...")
        root.addView(statusLine)

        val coverContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val metaContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val streamContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        root.addView(coverContainer)
        root.addView(metaContainer)
        root.addView(streamContainer)

        showBottomDialog(activity, root, 0.78f)

        val cookieSnap = HostAccountCookies.read(activity)
        Thread({
            try {
                val viewInfo = BiliApiClient.fetchViewInfo(resolved.bvid, cookieSnap.cookieHeader)
                val targetPage = resolveSelectedPage(viewInfo, resolved.cid)
                val playResult = runCatching {
                    BiliApiClient.fetchPlayUrl(
                        bvid = viewInfo.bvid,
                        cid = targetPage.cid,
                        cookie = cookieSnap.cookieHeader,
                        fallbackDurationSec = targetPage.durationSec.takeIf { it > 0L } ?: viewInfo.durationSec,
                    )
                }
                val coverBytes = runCatching {
                    if (viewInfo.picUrl.startsWith("http")) BiliApiClient.downloadBytes(viewInfo.picUrl) else null
                }.getOrNull()

                mainHandler.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    val loginTag = if (cookieSnap.hasSessdata) "已携带登录态" else "未登录"
                    statusLine.text = "来源：${resolved.source} · $loginTag"
                    statusLine.setTextColor(TEXT_SECONDARY)
                    statusLine.textSize = 12.5f

                    renderCoverSection(activity, coverContainer, viewInfo, coverBytes)
                    renderMetaSection(activity, metaContainer, viewInfo, targetPage)
                    renderStreamSection(activity, streamContainer, playResult)
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    statusLine.text = "拉取失败：${t.message ?: t.javaClass.simpleName}"
                    statusLine.setTextColor(ACCENT_PINK)
                }
            }
        }, "bilidl-stats").apply {
            isDaemon = true
            start()
        }
    }

    fun showDownload(activity: Activity) {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(
            sectionTitle(activity, "下载视频", 21f),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val historyBtn = compactChip(activity, "记录").apply {
            styleChip(activity, this, selected = false)
            setOnClickListener { showHistory(activity) }
        }
        headerRow.addView(historyBtn)
        root.addView(headerRow)

        val resolved = VideoIdentityResolver.resolve(activity)
        if (resolved == null) {
            root.addView(infoLine(activity, "状态", "未识别到当前视频 BVID，请退出重进视频页后再试"))
            showBottomDialog(activity, root, 0.45f)
            return
        }

        val titleView = TextView(activity).apply {
            text = "BVID：${resolved.bvid}"
            textSize = 14.5f
            setTextColor(TEXT_PRIMARY)
            setTextIsSelectable(true)
            setPadding(0, dp(activity, 2), 0, dp(activity, 4))
        }
        val statusView = TextView(activity).apply {
            text = "状态：正在获取视频信息与可用画质..."
            textSize = 14f
            setTextColor(TEXT_SECONDARY)
            setPadding(0, dp(activity, 4), 0, dp(activity, 8))
        }
        val pageContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val codecContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val buttonContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        root.addView(titleView)
        root.addView(statusView)
        root.addView(pageContainer)
        root.addView(codecContainer)
        root.addView(buttonContainer)

        showBottomDialog(activity, root, 0.75f)

        val cookieSnap = HostAccountCookies.read(activity)
        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        var savedCodec = prefs.getString(KEY_PREFERRED_CODEC, PlayUrlInfo.CODEC_AUTO) ?: PlayUrlInfo.CODEC_AUTO

        fun loadStreamsForPage(viewInfo: VideoViewInfo, page: VideoPageInfo) {
            codecContainer.removeAllViews()
            buttonContainer.removeAllViews()
        val loginTag = if (cookieSnap.hasSessdata) "已登录" else "未登录"
            statusView.text = "加载中…"
            statusView.setTextColor(TEXT_SECONDARY)

            Thread({
                val playResult = runCatching {
                    BiliApiClient.fetchPlayUrl(
                        bvid = viewInfo.bvid,
                        cid = page.cid,
                        cookie = cookieSnap.cookieHeader,
                        fallbackDurationSec = page.durationSec.takeIf { it > 0L } ?: viewInfo.durationSec,
                    )
                }
                mainHandler.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    playResult.onFailure { err ->
                        statusView.text = "加载失败：${err.message ?: err.javaClass.simpleName}"
                        statusView.setTextColor(ACCENT_PINK)
                    }.onSuccess { playInfo ->
                        val baseName = BvidCodec.buildOutputBaseName(
                            title = viewInfo.title,
                            bvid = viewInfo.bvid,
                            pageIndex = page.page,
                            totalPages = viewInfo.pages.size,
                        )
                        val availableCodecs = playInfo.availableVideoCodecs()
                        var activeCodec = if (savedCodec != PlayUrlInfo.CODEC_AUTO && savedCodec in availableCodecs) {
                            savedCodec
                        } else {
                            PlayUrlInfo.CODEC_AUTO
                        }
                        val codecChips = mutableListOf<Pair<String, Button>>()

                        fun renderQualityButtons() {
                            buttonContainer.removeAllViews()
                            val options = playInfo.optionsForCodec(activeCodec)
                            statusView.text = "$loginTag · $baseName.mp4"
                            statusView.setTextColor(TEXT_SECONDARY)

                            options.forEach { opt ->
                                val isActive = DownloadHistoryStore.isTaskActive(viewInfo.bvid, page.cid, opt.qn, opt.codecLabel)
                                val isDone = DownloadHistoryStore.findCompletedExact(activity, viewInfo.bvid, page.cid, opt.qn, opt.codecLabel) != null
                                val metaParts = buildList {
                                    add(opt.codecLabel)
                                    if (opt.width > 0 && opt.height > 0) add("${opt.width}×${opt.height}")
                                    if (opt.estimatedBytes > 0L) add(VideoDownloadManager.formatBytes(opt.estimatedBytes))
                                    if (isActive) add("下载中")
                                    else if (isDone) add("已下载")
                                }.joinToString(" · ")
                                val btn = styledButton(
                                    activity = activity,
                                    label = "${opt.description} · $metaParts",
                                    bgColor = if (isActive) CARD_COLOR else ACCENT_PINK,
                                ) {
                                    triggerDownloadWithDedup(
                                        activity = activity,
                                        viewInfo = viewInfo,
                                        page = page,
                                        baseName = baseName,
                                        option = opt,
                                        statusView = statusView,
                                        onStateChanged = { renderQualityButtons() },
                                    )
                                }
                                btn.isEnabled = !isActive
                                btn.alpha = if (isActive) 0.65f else 1f
                                buttonContainer.addView(
                                    btn,
                                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                        topMargin = dp(activity, 8)
                                    },
                                )
                            }
                        }

                        if (availableCodecs.size > 1) {
                            val chipRow = LinearLayout(activity).apply {
                                orientation = LinearLayout.HORIZONTAL
                            }
                            val entries = listOf(PlayUrlInfo.CODEC_AUTO to "自动") + availableCodecs.map { it to it }

                            fun updateChipStyles() {
                                codecChips.forEach { (key, chip) ->
                                    val selected = key == activeCodec
                                    chip.background = GradientDrawable().apply {
                                        setColor(if (selected) ACCENT_PINK else CARD_COLOR)
                                        cornerRadius = dp(activity, 8).toFloat()
                                    }
                                    chip.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                                }
                            }

                            entries.forEachIndexed { index, (codecKey, displayLabel) ->
                                val chip = Button(activity).apply {
                                    text = displayLabel
                                    isAllCaps = false
                                    textSize = 13f
                                    minHeight = 0
                                    minimumHeight = 0
                                    minWidth = 0
                                    minimumWidth = 0
                                    setTextColor(Color.WHITE)
                                    setPadding(dp(activity, 12), dp(activity, 7), dp(activity, 12), dp(activity, 7))
                                    setOnClickListener {
                                        if (activeCodec == codecKey) return@setOnClickListener
                                        activeCodec = codecKey
                                        savedCodec = codecKey
                                        prefs.edit().putString(KEY_PREFERRED_CODEC, codecKey).apply()
                                        updateChipStyles()
                                        renderQualityButtons()
                                    }
                                }
                                codecChips.add(codecKey to chip)
                                chipRow.addView(
                                    chip,
                                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                        if (index > 0) marginStart = dp(activity, 6)
                                    },
                                )
                            }
                            updateChipStyles()
                            codecContainer.addView(
                                chipRow,
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    bottomMargin = dp(activity, 4)
                                },
                            )
                        }

                        renderQualityButtons()
                    }
                }
            }, "bilidl-playurl").apply {
                isDaemon = true
                start()
            }
        }

        Thread({
            val viewResult = runCatching {
                BiliApiClient.fetchViewInfo(resolved.bvid, cookieSnap.cookieHeader)
            }
            mainHandler.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                viewResult.onFailure { err ->
                    statusView.text = "状态：获取视频信息失败：${err.message ?: err.javaClass.simpleName}"
                    statusView.setTextColor(ACCENT_PINK)
                }.onSuccess { viewInfo ->
                    titleView.text = "${viewInfo.title}\nBVID：${viewInfo.bvid}  ·  UP：${viewInfo.ownerName}"
                    var selectedPage = resolveSelectedPage(viewInfo, resolved.cid)

                    if (viewInfo.pages.size > 1) {
                        val pageBtn = styledButton(
                            activity = activity,
                            label = "分P：P${selectedPage.page}/${viewInfo.pages.size} ${selectedPage.part}（点击切换）",
                            bgColor = CARD_COLOR,
                        ) {}
                        pageBtn.setOnClickListener {
                            val labels = viewInfo.pages.map { "P${it.page} · ${it.part} (${formatDuration(it.durationSec)})" }.toTypedArray()
                            AlertDialog.Builder(activity)
                                .setTitle("选择分P")
                                .setItems(labels) { _, which ->
                                    selectedPage = viewInfo.pages[which]
                                    pageBtn.text = "分P：P${selectedPage.page}/${viewInfo.pages.size} ${selectedPage.part}（点击切换）"
                                    loadStreamsForPage(viewInfo, selectedPage)
                                }
                                .show()
                        }
                        pageContainer.addView(
                            pageBtn,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = dp(activity, 6)
                            },
                        )
                    }

                    loadStreamsForPage(viewInfo, selectedPage)
                }
            }
        }, "bilidl-view").apply {
            isDaemon = true
            start()
        }
    }

    private fun renderCoverSection(
        activity: Activity,
        container: LinearLayout,
        viewInfo: VideoViewInfo,
        coverBytes: ByteArray?,
    ) {
        container.removeAllViews()
        container.addView(sectionTitle(activity, "视频封面", 17f))
        if (coverBytes == null) {
            container.addView(infoLine(activity, "封面", "加载失败"))
            return
        }
        val ext = BiliApiClient.coverExtensionOf(viewInfo.picUrl)
        val bitmap = decodePreview(coverBytes)
        if (bitmap != null) {
            container.addView(
                ImageView(activity).apply {
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(bitmap)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(activity, 4)
                    bottomMargin = dp(activity, 8)
                },
            )
        }
        val baseName = BvidCodec.buildOutputBaseName(viewInfo.title, viewInfo.bvid)
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val saveBtn = styledButton(activity, "保存封面 (${ext.uppercase()} · ${coverBytes.size / 1024} KB)", ACCENT_PINK) {
            Thread({
                val res = VideoDownloadManager.saveCoverToGallery(activity.applicationContext, coverBytes, baseName, ext)
                mainHandler.post {
                    val msg = res.fold(
                        onSuccess = { "封面已保存：$it" },
                        onFailure = { "保存封面失败：${it.message}" },
                    )
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                }
            }, "bilidl-cover").start()
        }
        val copyBtn = styledButton(activity, "复制封面链接", CARD_COLOR) {
            copyText(activity, "cover_url", viewInfo.picUrl, "已复制封面链接")
        }
        row.addView(saveBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f).apply { marginEnd = dp(activity, 8) })
        row.addView(copyBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(row)
    }

    private fun renderMetaSection(
        activity: Activity,
        container: LinearLayout,
        viewInfo: VideoViewInfo,
        page: VideoPageInfo,
    ) {
        container.removeAllViews()
        container.addView(sectionTitle(activity, "基础信息", 17f))
        container.addView(infoLine(activity, "标题", viewInfo.title, selectable = true))
        val bvidLine = infoLine(activity, "BVID / AID", "${viewInfo.bvid} / av${viewInfo.aid}（点此复制 BVID）")
        bvidLine.setOnClickListener { copyText(activity, "bvid", viewInfo.bvid, "已复制 ${viewInfo.bvid}") }
        container.addView(bvidLine)
        container.addView(infoLine(activity, "UP主", "${viewInfo.ownerName} (UID ${viewInfo.ownerMid})"))
        container.addView(infoLine(activity, "分区 / 时长", "${viewInfo.tname.ifBlank { "未知" }} · ${formatDuration(viewInfo.durationSec)}"))
        if (viewInfo.pubdateSec > 0L) {
            val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(viewInfo.pubdateSec * 1000L))
            container.addView(infoLine(activity, "发布时间", dateStr))
        }
        if (viewInfo.pages.size > 1) {
            container.addView(infoLine(activity, "分P信息", "共 ${viewInfo.pages.size} P（当前 P${page.page} · ${page.part}）"))
        }
        val s = viewInfo.stat
        container.addView(
            infoLine(
                activity,
                "互动数据",
                "播放 ${formatCount(s.view)} · 点赞 ${formatCount(s.like)} · 投币 ${formatCount(s.coin)} · 收藏 ${formatCount(s.favorite)} · 弹幕 ${formatCount(s.danmaku)} · 评论 ${formatCount(s.reply)}",
            ),
        )
    }

    private fun renderStreamSection(
        activity: Activity,
        container: LinearLayout,
        playResult: Result<PlayUrlInfo>,
    ) {
        container.removeAllViews()
        container.addView(sectionTitle(activity, "可用音视频流规格", 17f))
        playResult.onFailure { err ->
            container.addView(infoLine(activity, "流信息", "拉取失败：${err.message ?: err.javaClass.simpleName}"))
        }.onSuccess { info ->
            if (info.allVideoStreams.isEmpty()) {
                val durl = info.downloadOptions.firstOrNull()
                if (durl != null) {
                    container.addView(infoLine(activity, "直链流", "${durl.description} · ${VideoDownloadManager.formatBytes(durl.estimatedBytes)}"))
                } else {
                    container.addView(infoLine(activity, "视频流", "接口未返回"))
                }
            } else {
                container.addView(subHeader(activity, "视频轨（共 ${info.allVideoStreams.size} 条）"))
                info.allVideoStreams.forEach { v ->
                    val codec = BiliApiClient.videoCodecLabel(v.codecId, v.codecs)
                    val res = if (v.width > 0 && v.height > 0) "${v.width}×${v.height}" else "未知分辨率"
                    val fps = if (v.frameRate.isNotBlank()) " · ${v.frameRate}fps" else ""
                    val est = if (info.durationSec > 0L && v.bandwidth > 0L) {
                        " · 约 ${VideoDownloadManager.formatBytes((v.bandwidth * info.durationSec) / 8L)}"
                    } else ""
                    container.addView(
                        compactLine(
                            activity,
                            "• ${v.qualityDesc} (QN ${v.qn}) | $codec | $res$fps | ${formatBitrate(v.bandwidth)}$est",
                        ),
                    )
                }
            }

            if (info.allAudioStreams.isNotEmpty()) {
                container.addView(subHeader(activity, "音频轨（共 ${info.allAudioStreams.size} 条）"))
                info.allAudioStreams.forEach { a ->
                    val est = if (info.durationSec > 0L && a.bandwidth > 0L) {
                        " · 约 ${VideoDownloadManager.formatBytes((a.bandwidth * info.durationSec) / 8L)}"
                    } else ""
                    container.addView(
                        compactLine(
                            activity,
                            "• ${a.label} (${a.codecs.ifBlank { a.mimeType }}) | ${formatBitrate(a.bandwidth)}$est",
                        ),
                    )
                }
            }
        }
    }

    private fun resolveSelectedPage(viewInfo: VideoViewInfo, preferredCid: Long?): VideoPageInfo {
        if (preferredCid != null && preferredCid > 0L) {
            viewInfo.pages.firstOrNull { it.cid == preferredCid }?.let { return it }
        }
        return viewInfo.pages.firstOrNull()
            ?: VideoPageInfo(page = 1, cid = viewInfo.defaultCid, part = "P1", durationSec = viewInfo.durationSec)
    }

    fun showShareSheet(
        activity: Activity,
        rawShareText: String,
        onOpenLogin: () -> Unit,
        onDismiss: () -> Unit,
    ) {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        // Header + Dual-Tab switcher (下载视频 | 视频数据)
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 8))
        }
        headerRow.addView(
            TextView(activity).apply {
                text = "BiliDL"
                textSize = 21f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ACCENT_PINK)
                setOnClickListener {
                    runCatching {
                        activity.startActivity(
                            Intent(activity, io.github.bilidl.MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            },
                        )
                    }
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        val tabDownload = compactChip(activity, "下载")
        val tabStats = compactChip(activity, "数据")
        val tabHistory = compactChip(activity, "记录").apply {
            styleChip(activity, this, selected = false)
            setOnClickListener { showHistory(activity) }
        }
        headerRow.addView(tabDownload, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(activity, 6) })
        headerRow.addView(tabStats, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(activity, 6) })
        headerRow.addView(tabHistory, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(headerRow)

        val storedSession = SecureSessionStore.load(activity)
        val cookieSnap = AccountCookieSnapshot(
            cookieHeader = storedSession?.cookieHeader.orEmpty(),
            hasSessdata = storedSession?.hasSessdata == true,
        )

        val accountRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(activity, 6))
        }
        val accountInfo = TextView(activity).apply {
            text = if (storedSession != null && storedSession.hasSessdata) {
                val vip = storedSession.vipLabel.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                "${storedSession.userName.ifBlank { "UID ${storedSession.uid}" }}$vip"
            } else {
                "未登录"
            }
            textSize = 12.5f
            setTextColor(TEXT_SECONDARY)
        }
        accountRow.addView(accountInfo, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        var activeDialog: AlertDialog? = null
        if (!cookieSnap.hasSessdata) {
            val loginLink = TextView(activity).apply {
                text = "登录 →"
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ACCENT_PINK)
                setPadding(dp(activity, 8), dp(activity, 4), 0, dp(activity, 4))
                setOnClickListener {
                    onOpenLogin()
                    activeDialog?.dismiss()
                }
            }
            accountRow.addView(loginLink)
        }
        root.addView(accountRow)

        val titleView = TextView(activity).apply {
            text = "解析中…"
            textSize = 14.5f
            setTextColor(TEXT_PRIMARY)
            setTextIsSelectable(true)
            setPadding(0, dp(activity, 2), 0, dp(activity, 4))
        }
        val statusView = TextView(activity).apply {
            text = ""
            textSize = 13f
            setTextColor(TEXT_SECONDARY)
            setPadding(0, dp(activity, 2), 0, dp(activity, 8))
        }
        root.addView(titleView)
        root.addView(statusView)

        val downloadPane = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val pageContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val codecContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val buttonContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        downloadPane.addView(pageContainer)
        downloadPane.addView(codecContainer)
        downloadPane.addView(buttonContainer)

        val statsPane = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val coverContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val metaContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val streamContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        statsPane.addView(coverContainer)
        statsPane.addView(metaContainer)
        statsPane.addView(streamContainer)

        root.addView(downloadPane)
        root.addView(statsPane)

        var activeTab = 0
        fun updateTabs() {
            styleChip(activity, tabDownload, selected = activeTab == 0)
            styleChip(activity, tabStats, selected = activeTab == 1)
            downloadPane.visibility = if (activeTab == 0) View.VISIBLE else View.GONE
            statsPane.visibility = if (activeTab == 1) View.VISIBLE else View.GONE
        }
        tabDownload.setOnClickListener { activeTab = 0; updateTabs() }
        tabStats.setOnClickListener { activeTab = 1; updateTabs() }
        updateTabs()

        activeDialog = showBottomDialog(activity, root, 0.78f, onDismiss = onDismiss)

        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        var savedCodec = prefs.getString(KEY_PREFERRED_CODEC, PlayUrlInfo.CODEC_AUTO) ?: PlayUrlInfo.CODEC_AUTO
        var cachedCoverBytes: ByteArray? = null

        fun loadStreamsForPage(viewInfo: VideoViewInfo, page: VideoPageInfo) {
            codecContainer.removeAllViews()
            buttonContainer.removeAllViews()
            statusView.text = "加载中…"
            statusView.setTextColor(TEXT_SECONDARY)

            Thread({
                val playResult = runCatching {
                    BiliApiClient.fetchPlayUrl(
                        bvid = viewInfo.bvid,
                        cid = page.cid,
                        cookie = cookieSnap.cookieHeader,
                        fallbackDurationSec = page.durationSec.takeIf { it > 0L } ?: viewInfo.durationSec,
                    )
                }
                if (cachedCoverBytes == null && viewInfo.picUrl.startsWith("http")) {
                    cachedCoverBytes = runCatching { BiliApiClient.downloadBytes(viewInfo.picUrl) }.getOrNull()
                }
                val coverBytesSnapshot = cachedCoverBytes
                mainHandler.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    renderCoverSection(activity, coverContainer, viewInfo, coverBytesSnapshot)
                    renderMetaSection(activity, metaContainer, viewInfo, page)
                    renderStreamSection(activity, streamContainer, playResult)

                    playResult.onFailure { err ->
                        statusView.text = "加载失败：${err.message ?: err.javaClass.simpleName}"
                        statusView.setTextColor(ACCENT_PINK)
                    }.onSuccess { playInfo ->
                        val baseName = BvidCodec.buildOutputBaseName(
                            title = viewInfo.title,
                            bvid = viewInfo.bvid,
                            pageIndex = page.page,
                            totalPages = viewInfo.pages.size,
                        )
                        val availableCodecs = playInfo.availableVideoCodecs()
                        var activeCodec = if (savedCodec != PlayUrlInfo.CODEC_AUTO && savedCodec in availableCodecs) {
                            savedCodec
                        } else {
                            PlayUrlInfo.CODEC_AUTO
                        }
                        val codecChips = mutableListOf<Pair<String, Button>>()

                        fun renderQualityButtons() {
                            buttonContainer.removeAllViews()
                            val options = playInfo.optionsForCodec(activeCodec)
                            statusView.text = "$baseName.mp4"
                            statusView.setTextColor(TEXT_SECONDARY)

                            options.forEach { opt ->
                                val isActive = DownloadHistoryStore.isTaskActive(viewInfo.bvid, page.cid, opt.qn, opt.codecLabel)
                                val isDone = DownloadHistoryStore.findCompletedExact(activity, viewInfo.bvid, page.cid, opt.qn, opt.codecLabel) != null
                                val metaParts = buildList {
                                    add(opt.codecLabel)
                                    if (opt.width > 0 && opt.height > 0) add("${opt.width}×${opt.height}")
                                    if (opt.estimatedBytes > 0L) add(VideoDownloadManager.formatBytes(opt.estimatedBytes))
                                    if (isActive) add("下载中")
                                    else if (isDone) add("已下载")
                                }.joinToString(" · ")
                                val btn = styledButton(
                                    activity = activity,
                                    label = "${opt.description} · $metaParts",
                                    bgColor = if (isActive) CARD_COLOR else ACCENT_PINK,
                                ) {
                                    triggerDownloadWithDedup(
                                        activity = activity,
                                        viewInfo = viewInfo,
                                        page = page,
                                        baseName = baseName,
                                        option = opt,
                                        statusView = statusView,
                                        onStateChanged = { renderQualityButtons() },
                                    )
                                }
                                btn.isEnabled = !isActive
                                btn.alpha = if (isActive) 0.65f else 1f
                                buttonContainer.addView(
                                    btn,
                                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                        topMargin = dp(activity, 8)
                                    },
                                )
                            }
                        }

                        if (availableCodecs.size > 1) {
                            val chipRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                            val entries = listOf(PlayUrlInfo.CODEC_AUTO to "自动") + availableCodecs.map { it to it }

                            fun updateChipStyles() {
                                codecChips.forEach { (key, chip) -> styleChip(activity, chip, selected = key == activeCodec) }
                            }

                            entries.forEachIndexed { index, (codecKey, displayLabel) ->
                                val chip = compactChip(activity, displayLabel).apply {
                                    setOnClickListener {
                                        if (activeCodec == codecKey) return@setOnClickListener
                                        activeCodec = codecKey
                                        savedCodec = codecKey
                                        prefs.edit().putString(KEY_PREFERRED_CODEC, codecKey).apply()
                                        updateChipStyles()
                                        renderQualityButtons()
                                    }
                                }
                                codecChips.add(codecKey to chip)
                                chipRow.addView(
                                    chip,
                                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                        if (index > 0) marginStart = dp(activity, 6)
                                    },
                                )
                            }
                            updateChipStyles()
                            codecContainer.addView(
                                chipRow,
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    bottomMargin = dp(activity, 4)
                                },
                            )
                        }

                        renderQualityButtons()
                    }
                }
            }, "bilidl-share-playurl").apply {
                isDaemon = true
                start()
            }
        }

        Thread({
            val initResult = runCatching {
                val parsed = BiliApiClient.resolveShareText(rawShareText)
                val viewInfo = BiliApiClient.fetchViewInfo(parsed.bvid, cookieSnap.cookieHeader)
                parsed to viewInfo
            }
            mainHandler.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                initResult.onFailure { err ->
                    titleView.text = "解析失败"
                    statusView.text = "状态：${err.message ?: err.javaClass.simpleName}"
                    statusView.setTextColor(ACCENT_PINK)
                }.onSuccess { (parsed, viewInfo) ->
                    titleView.text = "${viewInfo.title}\nBVID：${viewInfo.bvid}  ·  UP：${viewInfo.ownerName}"
                    var selectedPage = parsed.pageIndex?.let { idx ->
                        viewInfo.pages.firstOrNull { it.page == idx }
                    } ?: viewInfo.pages.firstOrNull()
                        ?: VideoPageInfo(1, viewInfo.defaultCid, "P1", viewInfo.durationSec)

                    if (viewInfo.pages.size > 1) {
                        val pageBtn = styledButton(
                            activity = activity,
                            label = "分P：P${selectedPage.page}/${viewInfo.pages.size} ${selectedPage.part}（点击切换）",
                            bgColor = CARD_COLOR,
                        ) {}
                        pageBtn.setOnClickListener {
                            val labels = viewInfo.pages.map { "P${it.page} · ${it.part} (${formatDuration(it.durationSec)})" }.toTypedArray()
                            AlertDialog.Builder(activity)
                                .setTitle("选择分P")
                                .setItems(labels) { _, which ->
                                    selectedPage = viewInfo.pages[which]
                                    pageBtn.text = "分P：P${selectedPage.page}/${viewInfo.pages.size} ${selectedPage.part}（点击切换）"
                                    loadStreamsForPage(viewInfo, selectedPage)
                                }
                                .show()
                        }
                        pageContainer.addView(
                            pageBtn,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = dp(activity, 6)
                            },
                        )
                    }

                    loadStreamsForPage(viewInfo, selectedPage)
                }
            }
        }, "bilidl-share-init").apply {
            isDaemon = true
            start()
        }
    }

    fun showHistory(activity: Activity) {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 4), 0, dp(activity, 8))
        }
        headerRow.addView(
            sectionTitle(activity, "下载列表与记录", 19f),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val clearBtn = compactChip(activity, "清空记录").apply {
            styleChip(activity, this, selected = false)
            setOnClickListener {
                DownloadHistoryStore.clearFinishedHistory(activity)
                Toast.makeText(activity, "已清空历史记录", Toast.LENGTH_SHORT).show()
            }
        }
        headerRow.addView(clearBtn)
        root.addView(headerRow)

        val listContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listContainer)

        fun refreshList() {
            if (activity.isFinishing || activity.isDestroyed) return
            listContainer.removeAllViews()
            val records = DownloadHistoryStore.getAllRecords(activity)
            val hasFinished = records.any { !it.isActive }
            clearBtn.visibility = if (hasFinished) View.VISIBLE else View.GONE

            if (records.isEmpty()) {
                listContainer.addView(
                    TextView(activity).apply {
                        text = "暂无下载任务或记录"
                        textSize = 14f
                        setTextColor(TEXT_SECONDARY)
                        setPadding(0, dp(activity, 16), 0, dp(activity, 16))
                    },
                )
                return
            }

            records.forEach { rec ->
                listContainer.addView(
                    buildHistoryRow(activity, rec),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(activity, 8)
                    },
                )
            }
        }

        val listener: () -> Unit = { mainHandler.post { refreshList() } }
        DownloadHistoryStore.addListener(listener)
        refreshList()

        showBottomDialog(activity, root, 0.72f) {
            DownloadHistoryStore.removeListener(listener)
        }
    }

    internal fun buildHistoryRow(activity: Activity, rec: DownloadRecord): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10))
            background = GradientDrawable().apply {
                setColor(CARD_COLOR)
                cornerRadius = dp(activity, 10).toFloat()
            }
        }

        val pageTag = if (rec.pageIndex > 1) " P${rec.pageIndex}" else ""
        row.addView(TextView(activity).apply {
            text = "${rec.title.ifBlank { rec.bvid }}$pageTag"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(TEXT_PRIMARY)
            maxLines = 2
        })

        val meta = buildList {
            add(rec.qualityDesc)
            add(rec.codecLabel)
            if (rec.sizeBytes > 0L) add(VideoDownloadManager.formatBytes(rec.sizeBytes))
        }.joinToString(" · ")
        row.addView(TextView(activity).apply {
            text = "$meta · ${rec.bvid}"
            textSize = 12f
            setTextColor(TEXT_SECONDARY)
            setPadding(0, dp(activity, 3), 0, dp(activity, 3))
        })

        val statusColor = when (rec.status) {
            DownloadStatus.COMPLETED -> Color.rgb(120, 215, 165)
            DownloadStatus.FAILED -> ACCENT_PINK
            else -> Color.rgb(255, 198, 109)
        }
        val statusSummary = when (rec.status) {
            DownloadStatus.QUEUED -> "排队中…"
            DownloadStatus.DOWNLOADING, DownloadStatus.MUXING -> "${rec.statusText} (${rec.progress}%)"
            DownloadStatus.COMPLETED -> {
                val timeStr = if (rec.finishedAtMs > 0L) {
                    SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(rec.finishedAtMs))
                } else ""
                "已完成${if (timeStr.isNotBlank()) " · $timeStr" else ""}${if (rec.contentUri.isNotBlank()) " · 点击播放" else ""}"
            }
            DownloadStatus.FAILED -> "失败：${rec.statusText}"
        }
        row.addView(TextView(activity).apply {
            text = statusSummary
            textSize = 12.5f
            setTextColor(statusColor)
        })

        if (rec.status == DownloadStatus.COMPLETED && rec.contentUri.isNotBlank()) {
            row.setOnClickListener {
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(Uri.parse(rec.contentUri), "video/mp4")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    activity.startActivity(intent)
                }.onFailure {
                    Toast.makeText(activity, "文件可能已移动或删除", Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (!rec.isActive) {
            row.setOnLongClickListener {
                DownloadHistoryStore.removeRecord(activity, rec.id)
                Toast.makeText(activity, "已删除该条记录", Toast.LENGTH_SHORT).show()
                true
            }
        }
        return row
    }

    private fun triggerDownloadWithDedup(
        activity: Activity,
        viewInfo: VideoViewInfo,
        page: VideoPageInfo,
        baseName: String,
        option: DownloadQualityOption,
        statusView: TextView,
        onStateChanged: () -> Unit,
    ) {
        if (DownloadHistoryStore.isVideoActive(viewInfo.bvid, page.cid)) {
            Toast.makeText(activity, "该视频已在下载队列中", Toast.LENGTH_SHORT).show()
            return
        }

        fun startNow(overwrite: Boolean) {
            val req = DownloadRequest(
                bvid = viewInfo.bvid,
                cid = page.cid,
                pageIndex = page.page,
                title = viewInfo.title,
                outputBaseName = baseName,
                option = option,
                overwriteExisting = overwrite,
            )
            when (
                VideoDownloadManager.enqueueDownload(activity, req) { msg, pct, finished ->
                    statusView.text = if (pct in 0..99) "$msg ($pct%)" else msg
                    statusView.setTextColor(if (msg.startsWith("下载失败")) ACCENT_PINK else TEXT_PRIMARY)
                    if (finished) onStateChanged()
                }
            ) {
                is EnqueueResult.Enqueued -> onStateChanged()
                EnqueueResult.AlreadyInQueue -> Toast.makeText(activity, "已在下载队列中", Toast.LENGTH_SHORT).show()
            }
        }

        val existingList = DownloadHistoryStore.findCompletedForVideo(activity, viewInfo.bvid, page.cid)
        if (existingList.isNotEmpty()) {
            val exact = existingList.firstOrNull {
                it.qn == option.qn && it.codecLabel.equals(option.codecLabel, ignoreCase = true)
            }
            val latest = exact ?: existingList.first()
            AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("已下载过该视频")
                .setMessage("历史记录：${latest.qualityDesc} · ${latest.codecLabel}\n是否重新下载？")
                .setNegativeButton("取消", null)
                .setPositiveButton("重新下载") { _, _ -> startNow(overwrite = true) }
                .show()
        } else {
            startNow(overwrite = false)
        }
    }

    private fun compactChip(activity: Activity, label: String) = Button(activity).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
        setTextColor(Color.WHITE)
        setPadding(dp(activity, 12), dp(activity, 7), dp(activity, 12), dp(activity, 7))
    }

    private fun styleChip(activity: Activity, chip: Button, selected: Boolean) {
        chip.background = GradientDrawable().apply {
            setColor(if (selected) ACCENT_PINK else CARD_COLOR)
            cornerRadius = dp(activity, 8).toFloat()
        }
        chip.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun showBottomDialog(
        activity: Activity,
        contentChild: LinearLayout,
        heightRatio: Float,
        onDismiss: (() -> Unit)? = null,
    ): AlertDialog {
        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            setPadding(dp(activity, 20), dp(activity, 16), dp(activity, 20), dp(activity, 12))
            setBackgroundColor(BG_COLOR)
            addView(contentChild)
        }
        val dialog = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar_MinWidth)
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .show()

        if (onDismiss != null) {
            dialog.setOnDismissListener { onDismiss() }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(ACCENT_PINK)
        dialog.window?.apply {
            setGravity(Gravity.BOTTOM)
            setBackgroundDrawable(
                GradientDrawable().apply {
                    setColor(BG_COLOR)
                    cornerRadii = floatArrayOf(
                        dp(activity, 18).toFloat(), dp(activity, 18).toFloat(),
                        dp(activity, 18).toFloat(), dp(activity, 18).toFloat(),
                        0f, 0f, 0f, 0f,
                    )
                },
            )
            val dm = activity.resources.displayMetrics
            setLayout(dm.widthPixels, (dm.heightPixels * heightRatio).toInt())
        }
        return dialog
    }

    private fun sectionTitle(activity: Activity, title: String, sizeSp: Float) = TextView(activity).apply {
        text = title
        textSize = sizeSp
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        setPadding(0, dp(activity, 10), 0, dp(activity, 6))
    }

    private fun subHeader(activity: Activity, title: String) = TextView(activity).apply {
        text = title
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ACCENT_PINK)
        setPadding(0, dp(activity, 8), 0, dp(activity, 4))
    }

    private fun infoLine(activity: Activity, label: String, value: String, selectable: Boolean = false) = TextView(activity).apply {
        text = "$label：$value"
        textSize = 14f
        setTextColor(TEXT_PRIMARY)
        setTextIsSelectable(selectable)
        setLineSpacing(dp(activity, 2).toFloat(), 1f)
        setPadding(0, dp(activity, 4), 0, dp(activity, 4))
    }

    private fun compactLine(activity: Activity, textValue: String) = TextView(activity).apply {
        text = textValue
        textSize = 13f
        setTextColor(TEXT_SECONDARY)
        setLineSpacing(dp(activity, 2).toFloat(), 1f)
        setPadding(0, dp(activity, 3), 0, dp(activity, 3))
    }

    private fun styledButton(activity: Activity, label: String, bgColor: Int, onClick: () -> Unit) = Button(activity).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        setTextColor(Color.WHITE)
        setPadding(dp(activity, 14), dp(activity, 11), dp(activity, 14), dp(activity, 11))
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(activity, 10).toFloat()
        }
        setOnClickListener { onClick() }
    }

    private fun copyText(context: Context, label: String, text: String, toast: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
    }

    private fun decodePreview(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= PREVIEW_MAX_WIDTH) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun formatBitrate(bps: Long): String = when {
        bps <= 0L -> "未知码率"
        bps >= 1_000_000L -> String.format(Locale.US, "%.2f Mbps", bps / 1_000_000.0)
        else -> "${bps / 1000L} kbps"
    }

    private fun formatDuration(sec: Long): String {
        if (sec <= 0L) return "00:00"
        val h = sec / 3600L
        val m = (sec % 3600L) / 60L
        val s = sec % 60L
        return if (h > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    private fun formatCount(n: Long): String = when {
        n >= 100_000_000L -> String.format(Locale.US, "%.2f亿", n / 100_000_000.0)
        n >= 10_000L -> String.format(Locale.US, "%.1f万", n / 10_000.0)
        else -> n.toString()
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
