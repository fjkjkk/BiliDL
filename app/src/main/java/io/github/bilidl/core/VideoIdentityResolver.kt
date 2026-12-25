package io.github.bilidl.core

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.Collections
import java.util.WeakHashMap

data class ResolvedVideo(
    val bvid: String,
    val cid: Long?,
    val source: String,
)

object VideoIdentityResolver {
    private val trackedIntents = Collections.synchronizedMap(WeakHashMap<Activity, Intent>())
    private val AV_SEGMENT_REGEX = Regex("""^(?:av|AV)([0-9]+)$""")
    private val DIGITS_ONLY_REGEX = Regex("""^[0-9]+$""")

    fun isVideoDetailActivity(activity: Activity): Boolean {
        val name = activity.javaClass.name
        return name.contains("VideoDetail", ignoreCase = true) ||
            name.contains("UnitedBizDetailsActivity", ignoreCase = true)
    }

    fun recordIntent(activity: Activity, intent: Intent?) {
        if (intent == null || !isVideoDetailActivity(activity)) return
        trackedIntents[activity] = intent
    }

    fun resolve(activity: Activity): ResolvedVideo? {
        val tracked = trackedIntents[activity]
        if (tracked != null) {
            extractFromIntent(tracked, "trackedIntent")?.let { return it }
        }
        val current = activity.intent
        if (current != null && current !== tracked) {
            extractFromIntent(current, "activityIntent")?.let { return it }
        }
        // Last resort only: scan view tree if intent had no video ID
        val decor = activity.window?.decorView
        if (decor != null) {
            searchBvidInViews(decor)?.let { bvid ->
                return ResolvedVideo(bvid = bvid, cid = null, source = "viewTree")
            }
        }
        return null
    }

    internal fun extractFromIntent(intent: Intent, origin: String): ResolvedVideo? {
        val uri = intent.data
        val extras = runCatching { intent.extras }.getOrNull()
        val extraCid = extractCidFromBundle(extras)

        if (uri != null) {
            extractFromUri(uri, "$origin.data", fallbackCid = extraCid)?.let { return it }
        }

        if (extras != null) {
            extractFromBundle(extras, "$origin.extras", fallbackCid = extraCid)?.let { return it }
        }

        return null
    }

    internal fun extractFromUri(uri: Uri, origin: String, fallbackCid: Long? = null): ResolvedVideo? {
        val cid = parsePositiveLong(safeQueryParam(uri, "cid")) ?: fallbackCid

        // 1. Query param: bvid
        BvidCodec.normalizeBvid(safeQueryParam(uri, "bvid"))?.let { bvid ->
            return ResolvedVideo(bvid = bvid, cid = cid, source = "$origin.query.bvid")
        }

        // 2. Structured path: bilibili://united_video/<aid>, bilibili://video/<id>, https://.../video/<id>
        val host = uri.host?.lowercase().orEmpty()
        val segments = runCatching { uri.pathSegments }.getOrNull().orEmpty()
        if ((host == "united_video" || host == "video") && segments.isNotEmpty()) {
            parseIdSegment(segments[0])?.let { bvid ->
                return ResolvedVideo(bvid = bvid, cid = cid, source = "$origin.hostPath($host)")
            }
        }
        for (i in 0 until segments.size - 1) {
            val seg = segments[i].lowercase()
            if (seg == "video" || seg == "united_video") {
                parseIdSegment(segments[i + 1])?.let { bvid ->
                    return ResolvedVideo(bvid = bvid, cid = cid, source = "$origin.path($seg)")
                }
            }
        }

        // 3. Query param: aid / avid
        val queryAid = parsePositiveLong(safeQueryParam(uri, "aid"))
            ?: parsePositiveLong(safeQueryParam(uri, "avid"))
        if (queryAid != null) {
            return ResolvedVideo(
                bvid = BvidCodec.aidToBvid(queryAid),
                cid = cid,
                source = "$origin.query.aid",
            )
        }

        // 4. Standalone path segment matching BV1... or av<digits> (NEVER query params like report_flow_data)
        for (seg in segments) {
            parseIdSegment(seg, allowBareDigits = false)?.let { bvid ->
                return ResolvedVideo(bvid = bvid, cid = cid, source = "$origin.segment")
            }
        }

        return null
    }

    private fun extractFromBundle(bundle: Bundle, origin: String, fallbackCid: Long?): ResolvedVideo? {
        // 1. Direct bvid keys
        for (key in listOf("bvid", "bv_id", "video_bvid")) {
            val raw = readBundleString(bundle, key) ?: continue
            val bvid = BvidCodec.normalizeBvid(raw) ?: BvidCodec.findBvidInText(raw)
            if (bvid != null) {
                return ResolvedVideo(bvid = bvid, cid = fallbackCid, source = "$origin.$key")
            }
        }

        // 2. Direct aid keys (Long / Int / String)
        for (key in listOf("aid", "avid", "video_aid")) {
            val aid = readBundlePositiveLong(bundle, key)
            if (aid != null) {
                return ResolvedVideo(
                    bvid = BvidCodec.aidToBvid(aid),
                    cid = fallbackCid,
                    source = "$origin.$key",
                )
            }
        }

        // 3. Embedded URL / link extras parsed structurally
        for (key in listOf("url", "link", "target_url", "uri")) {
            val raw = readBundleString(bundle, key) ?: continue
            val parsedUri = runCatching { Uri.parse(raw) }.getOrNull() ?: continue
            extractFromUri(parsedUri, "$origin.$key", fallbackCid = fallbackCid)?.let { return it }
        }

        return null
    }

    private fun parseIdSegment(segment: String, allowBareDigits: Boolean = true): String? {
        val clean = segment.trim()
        if (clean.isEmpty()) return null
        BvidCodec.normalizeBvid(clean)?.let { return it }
        val avMatch = AV_SEGMENT_REGEX.matchEntire(clean)
        if (avMatch != null) {
            val aid = avMatch.groupValues[1].toLongOrNull()
            if (aid != null && aid > 0L) return BvidCodec.aidToBvid(aid)
        }
        if (allowBareDigits && DIGITS_ONLY_REGEX.matches(clean)) {
            val aid = clean.toLongOrNull()
            if (aid != null && aid > 0L) return BvidCodec.aidToBvid(aid)
        }
        return null
    }

    private fun extractCidFromBundle(bundle: Bundle?): Long? {
        if (bundle == null) return null
        for (key in listOf("cid", "video_cid")) {
            readBundlePositiveLong(bundle, key)?.let { return it }
        }
        return null
    }

    private fun safeQueryParam(uri: Uri, key: String): String? {
        if (!uri.isHierarchical) return null
        return runCatching { uri.getQueryParameter(key) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun parsePositiveLong(raw: String?): Long? {
        return raw?.trim()?.toLongOrNull()?.takeIf { it > 0L }
    }

    @Suppress("DEPRECATION")
    private fun readBundleString(bundle: Bundle, key: String): String? {
        return runCatching {
            val value = bundle.get(key)
            (value as? String)?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun readBundlePositiveLong(bundle: Bundle, key: String): Long? {
        return runCatching {
            when (val value = bundle.get(key)) {
                is Long -> value.takeIf { it > 0L }
                is Int -> value.toLong().takeIf { it > 0L }
                is Number -> value.toLong().takeIf { it > 0L }
                is String -> value.trim().toLongOrNull()?.takeIf { it > 0L }
                else -> null
            }
        }.getOrNull()
    }

    private fun searchBvidInViews(view: View): String? {
        if (view is TextView) {
            val text = view.text?.toString()
            BvidCodec.findBvidInText(text)?.let { return it }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                searchBvidInViews(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}
