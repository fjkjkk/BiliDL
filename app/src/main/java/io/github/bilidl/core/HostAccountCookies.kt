package io.github.bilidl.core

import android.content.Context

data class AccountCookieSnapshot(
    val cookieHeader: String,
    val hasSessdata: Boolean,
)

object HostAccountCookies {
    fun read(context: Context): AccountCookieSnapshot {
        return runCatching {
            val accountsClass = context.classLoader.loadClass("com.bilibili.lib.accounts.BiliAccounts")
            val accounts = accountsClass.getMethod("get", Context::class.java).invoke(null, context)
            val info = accountsClass.getMethod("getAccountCookie").invoke(accounts)
                ?: return@runCatching AccountCookieSnapshot("", false)
            val cookies = info.javaClass.getField("cookies").get(info) as? List<*>
                ?: return@runCatching AccountCookieSnapshot("", false)

            val map = LinkedHashMap<String, String>()
            for (bean in cookies) {
                if (bean == null) continue
                val name = bean.javaClass.getField("name").get(bean)?.toString()?.trim().orEmpty()
                val value = bean.javaClass.getField("value").get(bean)?.toString()?.trim().orEmpty()
                if (name.isNotBlank() && value.isNotBlank() && !hasControlChar(name) && !hasControlChar(value)) {
                    map[name] = value
                }
            }
            val header = map.entries.joinToString("; ") { "${it.key}=${it.value}" }
            AccountCookieSnapshot(
                cookieHeader = header,
                hasSessdata = !map["SESSDATA"].isNullOrBlank(),
            )
        }.getOrDefault(AccountCookieSnapshot("", false))
    }

    private fun hasControlChar(s: String): Boolean {
        for (ch in s) {
            if (ch < ' ' || ch == '\u007F') return true
        }
        return false
    }
}
