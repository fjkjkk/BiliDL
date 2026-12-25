package io.github.bilidl.core

object BvidCodec {
    private const val BV_TABLE = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"
    private const val XOR_CODE = 23442827791579L
    private const val MAX_AID = 1L shl 51
    private val BVID_EXACT_REGEX = Regex("""^BV1[a-zA-Z0-9]{9}$""")
    private val BVID_FIND_REGEX = Regex("""\bBV1[a-zA-Z0-9]{9}\b""")
    private val ILLEGAL_FILE_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F\u007F]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val MULTI_UNDERSCORE_REGEX = Regex("""_{2,}""")

    fun aidToBvid(aid: Long): String {
        require(aid > 0L) { "aid must be positive: $aid" }
        val result = CharArray(12) { if (it < 3) "BV1"[it] else '0' }
        var value = (MAX_AID or aid) xor XOR_CODE
        var index = 11
        while (value > 0L && index >= 3) {
            result[index--] = BV_TABLE[(value % 58L).toInt()]
            value /= 58L
        }
        result[3] = result[9].also { result[9] = result[3] }
        result[4] = result[7].also { result[7] = result[4] }
        return String(result)
    }

    fun normalizeBvid(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.length != 12) return null
        val normalized = if (trimmed.startsWith("bv1")) "BV1" + trimmed.substring(3) else trimmed
        return normalized.takeIf { BVID_EXACT_REGEX.matches(it) }
    }

    fun findBvidInText(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return BVID_FIND_REGEX.find(text)?.value
    }

    fun sanitizeTitle(rawTitle: String?, maxLength: Int = 60): String {
        if (rawTitle.isNullOrBlank()) return ""
        var cleaned = ILLEGAL_FILE_CHARS.replace(rawTitle, "_")
        cleaned = MULTI_SPACE_REGEX.replace(cleaned, " ")
        cleaned = MULTI_UNDERSCORE_REGEX.replace(cleaned, "_")
        cleaned = cleaned.trim(' ', '.', '_', '-')
        if (cleaned.length > maxLength) {
            cleaned = cleaned.substring(0, maxLength).trim(' ', '.', '_', '-')
        }
        return cleaned
    }

    fun buildOutputBaseName(
        title: String?,
        bvid: String,
        pageIndex: Int = 1,
        totalPages: Int = 1,
    ): String {
        val safeTitle = sanitizeTitle(title)
        val pagePart = if (totalPages > 1) "_P$pageIndex" else ""
        return if (safeTitle.isNotBlank()) {
            "${safeTitle}${pagePart}_$bvid"
        } else {
            "${bvid}${pagePart}"
        }
    }
}
