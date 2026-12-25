package io.github.bilidl

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.bilidl.download.DownloadHistoryStore
import io.github.bilidl.security.SecureSessionStore
import io.github.bilidl.ui.BiliDialogs
import io.github.bilidl.ui.LoginActivity
import io.github.bilidl.ui.ShareDialogActivity

class MainActivity : Activity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var accountStatusView: TextView
    private lateinit var securityBadgeView: TextView
    private lateinit var loginBtn: Button
    private lateinit var logoutBtn: Button
    private lateinit var hideIconSwitch: Switch
    private lateinit var historyListBox: LinearLayout
    private lateinit var clearHistoryAction: TextView
    private val historyListener: () -> Unit = { mainHandler.post { refreshHistoryCard() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val dp = resources.displayMetrics.density
        val pad = (20 * dp + 0.5f).toInt()
        val gap = (12 * dp + 0.5f).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG_DARK)
            setPadding(pad, (48 * dp).toInt(), pad, pad)
        }

        // Minimal Header
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, 0, 0, (18 * dp).toInt())
        }
        headerRow.addView(TextView(this).apply {
            text = "BiliDL"
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ACCENT_PINK)
        })
        headerRow.addView(TextView(this).apply {
            val verName = runCatching {
                packageManager.getPackageInfo(packageName, 0).versionName
            }.getOrNull().orEmpty()
            text = if (verName.isNotBlank()) "v$verName" else ""
            textSize = 13f
            setTextColor(TEXT_MUTED)
            setPadding((8 * dp).toInt(), 0, 0, (4 * dp).toInt())
        })
        root.addView(headerRow)

        // Card 1: Account
        val accountCard = cardContainer(dp)
        accountCard.addView(cardTitle("账号"))
        accountStatusView = TextView(this).apply {
            textSize = 14.5f
            setTextColor(TEXT_PRIMARY)
            setPadding(0, (6 * dp).toInt(), 0, (2 * dp).toInt())
        }
        securityBadgeView = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(120, 215, 165))
            setPadding(0, 0, 0, (10 * dp).toInt())
        }
        accountCard.addView(accountStatusView)
        accountCard.addView(securityBadgeView)

        val accountActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        loginBtn = pillButton("登录", ACCENT_PINK) {
            startActivity(Intent(this, LoginActivity::class.java))
        }
        logoutBtn = pillButton("退出", Color.rgb(66, 66, 74)) {
            SecureSessionStore.clear(this)
            Toast.makeText(this, "已清除本地加密凭据", Toast.LENGTH_SHORT).show()
            refreshAccountState()
        }
        accountActions.addView(loginBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        accountActions.addView(
            logoutBtn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * dp).toInt()
            },
        )
        accountCard.addView(accountActions)
        root.addView(accountCard, cardLayoutParams(gap))

        // Card 2: Quick Parse
        val parseCard = cardContainer(dp)
        parseCard.addView(cardTitle("解析"))
        val urlInput = EditText(this).apply {
            hint = "粘贴链接或 BV 号"
            setTextColor(TEXT_PRIMARY)
            setHintTextColor(TEXT_MUTED)
            textSize = 14f
            setSingleLine(true)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.rgb(26, 26, 30))
                cornerRadius = 10f * dp
            }
        }
        val parseBtn = pillButton("解析", ACCENT_PINK) {
            val raw = urlInput.text?.toString().orEmpty().trim()
            if (raw.isEmpty()) {
                Toast.makeText(this, "请输入链接或 BV 号", Toast.LENGTH_SHORT).show()
                return@pillButton
            }
            startActivity(
                Intent(this, ShareDialogActivity::class.java).apply {
                    putExtra(ShareDialogActivity.EXTRA_SHARE_TEXT, raw)
                },
            )
        }
        parseCard.addView(
            urlInput,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8 * dp).toInt()
                bottomMargin = (10 * dp).toInt()
            },
        )
        parseCard.addView(parseBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(parseCard, cardLayoutParams(gap))

        // Card 3: Download Queue & History
        val historyCard = cardContainer(dp)
        val historyHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        historyHeader.addView(
            cardTitle("下载记录"),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        clearHistoryAction = TextView(this).apply {
            text = "清空"
            textSize = 12.5f
            setTextColor(TEXT_MUTED)
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), 0, (4 * dp).toInt())
            setOnClickListener {
                DownloadHistoryStore.clearFinishedHistory(this@MainActivity)
                Toast.makeText(this@MainActivity, "已清空历史记录", Toast.LENGTH_SHORT).show()
            }
        }
        historyHeader.addView(clearHistoryAction)
        historyCard.addView(historyHeader)
        historyListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        historyCard.addView(
            historyListBox,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (6 * dp).toInt()
            },
        )
        root.addView(historyCard, cardLayoutParams(gap))

        // Card 4: Hide Launcher Icon Toggle
        val toggleCard = cardContainer(dp)
        val toggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val toggleLabelBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        toggleLabelBox.addView(cardTitle("隐藏桌面图标"))
        toggleLabelBox.addView(TextView(this).apply {
            text = "可通过 LSPosed 或分享入口打开"
            textSize = 12f
            setTextColor(TEXT_MUTED)
            setPadding(0, (2 * dp).toInt(), 0, 0)
        })
        hideIconSwitch = Switch(this).apply {
            isChecked = isLauncherIconHidden()
            setOnCheckedChangeListener { _, isChecked ->
                setLauncherIconHidden(isChecked)
            }
        }
        toggleRow.addView(toggleLabelBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toggleRow.addView(hideIconSwitch)
        toggleCard.addView(toggleRow)
        root.addView(toggleCard, cardLayoutParams(gap))

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(BG_DARK)
            addView(root)
        })

        requestNotificationPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        refreshAccountState()
        refreshHistoryCard()
        hideIconSwitch.isChecked = isLauncherIconHidden()
        DownloadHistoryStore.addListener(historyListener)
    }

    override fun onPause() {
        DownloadHistoryStore.removeListener(historyListener)
        super.onPause()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2001)
        }
    }

    private fun refreshAccountState() {
        val session = SecureSessionStore.load(this)
        if (session != null && session.hasSessdata) {
            val vip = session.vipLabel.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            accountStatusView.text = "${session.userName.ifBlank { "UID ${session.uid}" }}$vip"
            securityBadgeView.visibility = View.VISIBLE
            securityBadgeView.text = SecureSessionStore.securityLevelLabel(this)
            loginBtn.text = "切换"
            logoutBtn.visibility = View.VISIBLE
        } else {
            accountStatusView.text = "未登录"
            securityBadgeView.visibility = View.GONE
            loginBtn.text = "登录"
            logoutBtn.visibility = View.GONE
        }
    }

    private fun refreshHistoryCard() {
        if (isFinishing || isDestroyed) return
        val dp = resources.displayMetrics.density
        historyListBox.removeAllViews()
        val records = DownloadHistoryStore.getAllRecords(this)
        clearHistoryAction.visibility = if (records.any { !it.isActive }) View.VISIBLE else View.GONE

        if (records.isEmpty()) {
            historyListBox.addView(TextView(this).apply {
                text = "暂无记录"
                textSize = 13f
                setTextColor(TEXT_MUTED)
                setPadding(0, (4 * dp).toInt(), 0, (2 * dp).toInt())
            })
            return
        }

        val preview = records.take(5)
        preview.forEach { rec ->
            historyListBox.addView(
                BiliDialogs.buildHistoryRow(this, rec),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (6 * dp).toInt()
                },
            )
        }

        if (records.size > preview.size) {
            val moreBtn = pillButton("查看全部 (${records.size})", Color.rgb(52, 52, 60)) {
                BiliDialogs.showHistory(this)
            }
            historyListBox.addView(
                moreBtn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (8 * dp).toInt()
                },
            )
        }
    }

    private fun launcherAliasComponent(): ComponentName =
        ComponentName(this, "$packageName.LauncherAlias")

    private fun isLauncherIconHidden(): Boolean {
        val state = packageManager.getComponentEnabledSetting(launcherAliasComponent())
        return state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }

    private fun setLauncherIconHidden(hidden: Boolean) {
        if (hidden == isLauncherIconHidden()) return
        val newState = if (hidden) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        runCatching {
            packageManager.setComponentEnabledSetting(
                launcherAliasComponent(),
                newState,
                PackageManager.DONT_KILL_APP,
            )
            Toast.makeText(
                this,
                if (hidden) "已隐藏桌面图标" else "已恢复桌面图标",
                Toast.LENGTH_SHORT,
            ).show()
        }.onFailure {
            Toast.makeText(this, "切换失败：${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun cardContainer(dp: Float): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = (16 * dp + 0.5f).toInt()
        setPadding(p, p, p, p)
        background = GradientDrawable().apply {
            setColor(CARD_BG)
            cornerRadius = 14f * dp
        }
    }

    private fun cardLayoutParams(bottomGap: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = bottomGap
        }

    private fun cardTitle(title: String) = TextView(this).apply {
        text = title
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
    }

    private fun pillButton(label: String, bgColor: Int, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13.5f
            setTextColor(Color.WHITE)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 10f * dp
            }
            setOnClickListener { onClick() }
        }
    }

    companion object {
        private val BG_DARK = Color.rgb(20, 20, 24)
        private val CARD_BG = Color.rgb(34, 34, 40)
        private val ACCENT_PINK = Color.rgb(251, 114, 153)
        private val TEXT_PRIMARY = Color.rgb(242, 242, 245)
        private val TEXT_MUTED = Color.rgb(145, 145, 156)
    }
}
