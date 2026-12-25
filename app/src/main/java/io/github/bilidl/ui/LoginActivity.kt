package io.github.bilidl.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.bilidl.net.BiliApiClient
import io.github.bilidl.net.QrLoginSession
import io.github.bilidl.net.QrPollState
import io.github.bilidl.security.SecureSessionStore
import io.github.bilidl.security.StoredAccountSession
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

class LoginActivity : Activity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionCaptured = AtomicBoolean(false)
    private val destroyed = AtomicBoolean(false)
    private val pollInFlight = AtomicBoolean(false)

    private var currentQrSession: QrLoginSession? = null
    private var webView: WebView? = null
    private lateinit var appAuthPane: ScrollView
    private lateinit var webPane: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var jumpBiliBtn: Button

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (destroyed.get() || sessionCaptured.get()) return
            pollOnce()
            mainHandler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        val dp = resources.displayMetrics.density
        val pad = (18 * dp + 0.5f).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG_DARK)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(30, 30, 36))
            setPadding(pad, (40 * dp).toInt(), pad, (12 * dp).toInt())
        }
        topBar.addView(
            TextView(this).apply {
                text = "登录"
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        topBar.addView(smallButton("关闭", Color.rgb(66, 66, 74)) { finish() })
        root.addView(topBar)

        val authContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        // Primary card: One-tap Bilibili App Authorization
        val heroCard = cardBox(dp)
        heroCard.addView(TextView(this).apply {
            text = "B 站客户端授权"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })

        statusView = TextView(this).apply {
            text = "准备中…"
            textSize = 13f
            setTextColor(TEXT_SECONDARY)
            setPadding(0, (6 * dp).toInt(), 0, (14 * dp).toInt())
        }
        heroCard.addView(statusView)

        jumpBiliBtn = actionButton("跳转 B 站一键登录", ACCENT_PINK) {
            launchBilibiliAuth()
        }.apply {
            isEnabled = false
            alpha = 0.55f
        }
        heroCard.addView(
            jumpBiliBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        val secondaryRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        secondaryRow.addView(
            actionButton("刷新", Color.rgb(54, 54, 62)) { requestNewQrSession() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        secondaryRow.addView(
            actionButton("复制链接", Color.rgb(54, 54, 62)) {
                val url = currentQrSession?.url
                if (url.isNullOrBlank()) {
                    Toast.makeText(this, "尚未就绪", Toast.LENGTH_SHORT).show()
                } else {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("bili_auth_url", url))
                    Toast.makeText(this, "已复制授权链接", Toast.LENGTH_SHORT).show()
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * dp).toInt()
            },
        )
        heroCard.addView(
            secondaryRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8 * dp).toInt()
            },
        )
        authContent.addView(
            heroCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (14 * dp).toInt()
            },
        )

        // Minimal fallback actions row
        val fallbackRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fallbackRow.addView(
            actionButton("网页登录", CARD_BG) { openMobileWebLogin() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        fallbackRow.addView(
            actionButton("导入 Cookie", CARD_BG) { showManualCookieDialog() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * dp).toInt()
            },
        )
        authContent.addView(fallbackRow)

        appAuthPane = ScrollView(this).apply {
            isFillViewport = true
            addView(authContent)
        }
        webPane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        root.addView(appAuthPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(webPane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        requestNewQrSession()
    }

    override fun onResume() {
        super.onResume()
        if (currentQrSession != null && !sessionCaptured.get()) {
            pollOnce()
        }
    }

    override fun onDestroy() {
        destroyed.set(true)
        mainHandler.removeCallbacks(pollRunnable)
        wipeAllWebViewResidue()
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    private fun requestNewQrSession() {
        mainHandler.removeCallbacks(pollRunnable)
        currentQrSession = null
        jumpBiliBtn.isEnabled = false
        jumpBiliBtn.alpha = 0.55f
        statusView.text = "准备中…"
        statusView.setTextColor(TEXT_SECONDARY)

        Thread({
            val res = runCatching { BiliApiClient.generateQrLogin() }
            mainHandler.post {
                if (destroyed.get() || isFinishing) return@post
                res.onFailure { err ->
                    statusView.text = "获取失败：${err.message ?: err.javaClass.simpleName}"
                    statusView.setTextColor(ACCENT_PINK)
                }.onSuccess { qr ->
                    currentQrSession = qr
                    jumpBiliBtn.isEnabled = true
                    jumpBiliBtn.alpha = 1f
                    statusView.text = "已就绪"
                    statusView.setTextColor(Color.rgb(120, 215, 165))
                    mainHandler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
                }
            }
        }, "bilidl-qr-gen").apply {
            isDaemon = true
            start()
        }
    }

    private fun launchBilibiliAuth() {
        val qr = currentQrSession ?: return
        val encoded = URLEncoder.encode(qr.url, "UTF-8")
        val deepLink = Uri.parse("bilibili://browser?url=$encoded")
        val intent = Intent(Intent.ACTION_VIEW, deepLink).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching {
            startActivity(intent)
            true
        }.getOrDefault(false)

        if (launched) {
            statusView.text = "等待在 B 站确认…"
            statusView.setTextColor(ACCENT_PINK)
        } else {
            Toast.makeText(this, "未检测到 B 站客户端，请使用网页登录", Toast.LENGTH_SHORT).show()
        }
    }

    private fun pollOnce() {
        val qr = currentQrSession ?: return
        if (sessionCaptured.get() || !pollInFlight.compareAndSet(false, true)) return

        Thread({
            val state = runCatching { BiliApiClient.pollQrLogin(qr.qrcodeKey) }
                .getOrElse { QrPollState.Error(it.message ?: it.javaClass.simpleName) }
            pollInFlight.set(false)
            mainHandler.post {
                if (destroyed.get() || isFinishing || sessionCaptured.get()) return@post
                when (state) {
                    QrPollState.WaitingScan -> Unit
                    QrPollState.ScannedPendingConfirm -> {
                        statusView.text = "请在 B 站点击确认…"
                        statusView.setTextColor(ACCENT_PINK)
                    }
                    QrPollState.Expired -> {
                        mainHandler.removeCallbacks(pollRunnable)
                        jumpBiliBtn.isEnabled = false
                        jumpBiliBtn.alpha = 0.55f
                        statusView.text = "已过期，请刷新"
                        statusView.setTextColor(ACCENT_PINK)
                    }
                    is QrPollState.Success -> {
                        if (sessionCaptured.compareAndSet(false, true)) {
                            mainHandler.removeCallbacks(pollRunnable)
                            statusView.text = "校验中…"
                            statusView.setTextColor(Color.rgb(120, 215, 165))
                            verifyAndSaveCookie(state.cookieHeader)
                        }
                    }
                    is QrPollState.Error -> Unit
                }
            }
        }, "bilidl-qr-poll").apply {
            isDaemon = true
            start()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openMobileWebLogin() {
        val dp = resources.displayMetrics.density
        appAuthPane.visibility = View.GONE
        webPane.visibility = View.VISIBLE
        if (webView != null) return

        val subBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(28, 28, 34))
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
        }
        subBar.addView(
            TextView(this).apply {
                text = "网页登录"
                textSize = 13f
                setTextColor(TEXT_SECONDARY)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        subBar.addView(smallButton("返回", Color.rgb(58, 58, 66)) {
            webPane.visibility = View.GONE
            appAuthPane.visibility = View.VISIBLE
        })
        webPane.addView(subBar)

        wipeWebViewCookiesOnly()
        val wv = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = BiliApiClient.MOBILE_UA
            @Suppress("DEPRECATION")
            settings.saveFormData = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url?.toString().orEmpty()
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        checkWebViewCookies()
                        return false
                    }
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    checkWebViewCookies()
                }
            }
        }
        webView = wv
        webPane.addView(wv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        wv.loadUrl(MOBILE_LOGIN_URL)
    }

    private fun checkWebViewCookies() {
        if (sessionCaptured.get()) return
        val cm = CookieManager.getInstance()
        val combined = listOf(
            cm.getCookie("https://www.bilibili.com"),
            cm.getCookie("https://m.bilibili.com"),
            cm.getCookie("https://api.bilibili.com"),
            cm.getCookie("https://passport.bilibili.com"),
        ).filterNotNull().joinToString("; ")

        val normalized = normalizeCookieHeader(combined)
        if (!normalized.contains("SESSDATA=")) return
        if (!sessionCaptured.compareAndSet(false, true)) return

        mainHandler.removeCallbacks(pollRunnable)
        verifyAndSaveCookie(normalized)
    }

    private fun showManualCookieDialog() {
        val dp = resources.displayMetrics.density
        val input = EditText(this).apply {
            hint = "SESSDATA=..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(140, 140, 150))
            minLines = 3
            maxLines = 6
            textSize = 13.5f
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (4 * dp).toInt())
            addView(input)
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("导入 Cookie")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                val raw = input.text?.toString().orEmpty().trim()
                val normalized = normalizeCookieHeader(raw)
                if (!normalized.contains("SESSDATA=")) {
                    Toast.makeText(this, "缺少 SESSDATA", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (sessionCaptured.compareAndSet(false, true)) {
                    mainHandler.removeCallbacks(pollRunnable)
                    statusView.text = "校验中…"
                    verifyAndSaveCookie(normalized)
                }
            }
            .show()
    }

    private fun verifyAndSaveCookie(cookieHeader: String) {
        Thread({
            val result = runCatching {
                val nav = BiliApiClient.fetchNavAccountInfo(cookieHeader)
                if (!nav.isLogin || nav.mid <= 0L) {
                    error("登录态无效")
                }
                val session = StoredAccountSession(
                    cookieHeader = cookieHeader,
                    uid = nav.mid.toString(),
                    userName = nav.userName,
                    vipLabel = nav.vipLabel,
                    savedAtMs = System.currentTimeMillis(),
                )
                SecureSessionStore.save(applicationContext, session)
                session
            }
            mainHandler.post {
                if (destroyed.get() || isFinishing) return@post
                result.onFailure { err ->
                    sessionCaptured.set(false)
                    statusView.text = "失败：${err.message ?: err.javaClass.simpleName}"
                    statusView.setTextColor(ACCENT_PINK)
                    Toast.makeText(this, "登录失败：${err.message}", Toast.LENGTH_SHORT).show()
                }.onSuccess { session ->
                    wipeAllWebViewResidue()
                    Toast.makeText(
                        this,
                        "已登录：${session.userName.ifBlank { "UID ${session.uid}" }}",
                        Toast.LENGTH_SHORT,
                    ).show()
                    setResult(RESULT_OK)
                    finish()
                }
            }
        }, "bilidl-login-verify").apply {
            isDaemon = true
            start()
        }
    }

    private fun normalizeCookieHeader(raw: String): String {
        val map = LinkedHashMap<String, String>()
        raw.split(';').forEach { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) return@forEach
            val name = part.substring(0, idx).trim()
            val value = part.substring(idx + 1).trim()
            if (name.isNotBlank() && value.isNotBlank() && !hasControlChar(name) && !hasControlChar(value)) {
                map[name] = value
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun hasControlChar(s: String): Boolean {
        for (ch in s) {
            if (ch < ' ' || ch == '\u007F') return true
        }
        return false
    }

    private fun wipeWebViewCookiesOnly() {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
    }

    private fun wipeAllWebViewResidue() {
        if (webView == null) return
        wipeWebViewCookiesOnly()
        runCatching { WebStorage.getInstance().deleteAllData() }
        runCatching {
            webView?.apply {
                stopLoading()
                clearCache(true)
                clearFormData()
                clearHistory()
            }
        }
    }

    private fun cardBox(dp: Float) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = (16 * dp + 0.5f).toInt()
        setPadding(p, p, p, p)
        background = GradientDrawable().apply {
            setColor(CARD_BG)
            cornerRadius = 14f * dp
        }
    }

    private fun actionButton(label: String, bgColor: Int, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13.5f
            setTextColor(Color.WHITE)
            setPadding((12 * dp).toInt(), (11 * dp).toInt(), (12 * dp).toInt(), (11 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 10f * dp
            }
            setOnClickListener { onClick() }
        }
    }

    private fun smallButton(label: String, bgColor: Int, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12.5f
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setTextColor(Color.WHITE)
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 8f * dp
            }
            setOnClickListener { onClick() }
        }
    }

    companion object {
        private const val MOBILE_LOGIN_URL = "https://passport.bilibili.com/h5-app/passport/login"
        private const val POLL_INTERVAL_MS = 1500L
        private val BG_DARK = Color.rgb(20, 20, 24)
        private val CARD_BG = Color.rgb(34, 34, 40)
        private val ACCENT_PINK = Color.rgb(251, 114, 153)
        private val TEXT_SECONDARY = Color.rgb(160, 160, 172)
    }
}
