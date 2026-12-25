package io.github.bilidl.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

class ShareDialogActivity : Activity() {
    private var sharedText: String = ""
    private var reopeningForLogin = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedText = extractSharedText(intent)
        if (sharedText.isBlank()) {
            Toast.makeText(this, "未接收到可解析的视频链接或 BV 号", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        openSheet()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent == null) return
        val next = extractSharedText(intent)
        if (next.isNotBlank()) {
            sharedText = next
            openSheet()
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_LOGIN) {
            reopeningForLogin = false
            if (resultCode == RESULT_OK) {
                openSheet()
            } else {
                finish()
            }
        }
    }

    private fun openSheet() {
        BiliDialogs.showShareSheet(
            activity = this,
            rawShareText = sharedText,
            onOpenLogin = {
                reopeningForLogin = true
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(this, LoginActivity::class.java), REQ_LOGIN)
            },
            onDismiss = {
                if (!reopeningForLogin && !isFinishing) {
                    finish()
                }
            },
        )
    }

    private fun extractSharedText(intent: Intent?): String {
        if (intent == null) return ""
        intent.getStringExtra(EXTRA_SHARE_TEXT)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (text.isNotEmpty()) return text
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        if (subject.isNotEmpty()) return subject
        return intent.dataString?.trim().orEmpty()
    }

    companion object {
        const val EXTRA_SHARE_TEXT = "io.github.bilidl.EXTRA_SHARE_TEXT"
        private const val REQ_LOGIN = 1001
    }
}
