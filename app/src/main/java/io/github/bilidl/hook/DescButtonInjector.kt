package io.github.bilidl.hook

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Color
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.View
import android.widget.TextView
import io.github.bilidl.core.VideoIdentityResolver
import io.github.bilidl.ui.BiliDialogs
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

object DescButtonInjector {
    private const val LABEL_STATS = "视频数据"
    private const val LABEL_DOWNLOAD = "下载视频"
    private val EXISTING_MARKERS = listOf(LABEL_STATS, LABEL_DOWNLOAD)
    private val ACCENT_PINK = Color.parseColor("#FB7299")

    private val ALLOWED_DESC_RES_NAMES = setOf(
        "desc",
        "tv_desc",
        "expandable_desc",
        "video_desc",
        "tv_description",
        "intro_desc",
        "ugc_desc",
        "archive_desc",
        "detail_desc",
        "desc_text",
        "desc_content",
        "video_detail_desc",
    )

    private val BLOCKED_DESC_KEYWORDS = listOf(
        "vote", "poll", "dialog", "reply", "comment",
        "goods", "mall", "shop", "item", "badge",
        "honor", "award", "card", "banner", "author",
        "user", "header", "footer", "notice", "guide", "toast",
    )

    fun install(module: XposedModule, log: (String, Throwable?) -> Unit) {
        hookActivityIntents(module, log)
        hookDescTextView(module, log)
    }

    private fun hookActivityIntents(module: XposedModule, log: (String, Throwable?) -> Unit) {
        runCatching {
            val onNewIntent = Activity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java).apply {
                isAccessible = true
            }
            module.hook(onNewIntent)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val activity = chain.getThisObject() as? Activity
                    val intent = chain.getArgs().firstOrNull() as? Intent
                    if (activity != null && intent != null) {
                        VideoIdentityResolver.recordIntent(activity, intent)
                    }
                    chain.proceed()
                }
        }.onFailure { log("Failed to hook Activity.onNewIntent", it) }

        runCatching {
            val setIntent = Activity::class.java.getDeclaredMethod("setIntent", Intent::class.java).apply {
                isAccessible = true
            }
            module.hook(setIntent)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val activity = chain.getThisObject() as? Activity
                    val intent = chain.getArgs().firstOrNull() as? Intent
                    if (activity != null && intent != null) {
                        VideoIdentityResolver.recordIntent(activity, intent)
                    }
                    chain.proceed()
                }
        }.onFailure { log("Failed to hook Activity.setIntent", it) }
    }

    private fun hookDescTextView(module: XposedModule, log: (String, Throwable?) -> Unit) {
        runCatching {
            val setText = TextView::class.java.getMethod(
                "setText",
                CharSequence::class.java,
                TextView.BufferType::class.java,
            )
            module.hook(setText)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val args = chain.getArgs().toMutableList()
                    runCatching {
                        val tv = chain.getThisObject() as? TextView ?: return@runCatching
                        if (tv.id == View.NO_ID) return@runCatching
                        val activity = findActivity(tv.context) ?: return@runCatching
                        if (!VideoIdentityResolver.isVideoDetailActivity(activity)) return@runCatching

                        val resName = runCatching { tv.resources.getResourceEntryName(tv.id) }
                            .getOrNull()
                            ?.lowercase()
                            ?: return@runCatching
                        if (!isTargetDescResName(resName)) return@runCatching

                        val rawText = args.getOrNull(0) as? CharSequence ?: ""
                        val textStr = rawText.toString()
                        if (EXISTING_MARKERS.any { textStr.contains(it) }) return@runCatching

                        // Support both non-blank and blank video descriptions cleanly
                        if (textStr.isBlank() && tv.visibility == View.GONE) return@runCatching

                        tv.isFocusable = true
                        tv.isClickable = true
                        tv.isEnabled = true
                        tv.setTextIsSelectable(true)
                        tv.movementMethod = LinkMovementMethod.getInstance()

                        val builder = SpannableStringBuilder(rawText)
                        if (textStr.isNotBlank()) {
                            builder.append("\n\n ")
                        } else {
                            builder.append(" ")
                        }
                        builder.append(createLinkSpan(LABEL_STATS) { widget ->
                            val target = findActivity(widget.context) ?: activity
                            BiliDialogs.showStats(target)
                        })
                        builder.append("  |  ")
                        builder.append(createLinkSpan(LABEL_DOWNLOAD) { widget ->
                            val target = findActivity(widget.context) ?: activity
                            BiliDialogs.showDownload(target)
                        })
                        builder.append(" ")
                        args[0] = builder
                    }.onFailure {
                        log("DescButtonInjector hook error", it)
                    }
                    chain.proceed(args.toTypedArray())
                }
            log("Hooked TextView.setText for video stats & download injection", null)
        }.onFailure {
            log("Failed to hook TextView.setText", it)
        }
    }

    private fun createLinkSpan(label: String, onClickAction: (View) -> Unit): SpannableString {
        return SpannableString(label).apply {
            setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        onClickAction(widget)
                    }

                    override fun updateDrawState(ds: TextPaint) {
                        super.updateDrawState(ds)
                        ds.color = ACCENT_PINK
                        ds.isUnderlineText = false
                    }
                },
                0,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }

    private fun findActivity(context: Context?): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    private fun isTargetDescResName(resName: String): Boolean {
        if (resName in ALLOWED_DESC_RES_NAMES) return true
        if (BLOCKED_DESC_KEYWORDS.any { resName.contains(it) }) return false
        return resName == "desc" ||
            resName == "tv_desc" ||
            resName == "video_desc" ||
            resName.endsWith("_desc") ||
            resName.endsWith("_description") ||
            resName.startsWith("desc_")
    }
}
