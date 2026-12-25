package io.github.bilidl

import io.github.bilidl.net.BiliApiClient
import io.github.bilidl.security.SecureSessionStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

class SecureSessionStoreTest {
    @Test
    fun aes256GcmEncryptDecryptRoundTripWithUniqueRandomIv() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val secret = """{"cookie":"SESSDATA=secret_token_123; bili_jct=abc","uid":"12345"}""".toByteArray(Charsets.UTF_8)

        val enc1 = SecureSessionStore.encryptWithKey(secret, key)
        val enc2 = SecureSessionStore.encryptWithKey(secret, key)

        assertEquals(12, enc1.iv.size)
        assertFalse("Each encryption must use a fresh random IV", enc1.iv.contentEquals(enc2.iv))
        assertFalse("Ciphertext must not match plaintext", enc1.ciphertext.contentEquals(secret))

        val dec1 = SecureSessionStore.decryptWithKey(enc1, key)
        val dec2 = SecureSessionStore.decryptWithKey(enc2, key)
        assertArrayEquals(secret, dec1)
        assertArrayEquals(secret, dec2)
    }

    @Test(expected = AEADBadTagException::class)
    fun aes256GcmRejectsTamperedCiphertext() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val enc = SecureSessionStore.encryptWithKey("SESSDATA=top_secret".toByteArray(Charsets.UTF_8), key)
        val tampered = enc.ciphertext.copyOf()
        tampered[0] = (tampered[0].toInt() xor 0xFF).toByte()
        SecureSessionStore.decryptWithKey(
            SecureSessionStore.EncryptedPayload(enc.iv, tampered),
            key,
        )
    }

    @Test
    fun shareTextParserHandlesBvidPageAvAndShortUrlWithoutAv2avHijack() {
        val bvShare = BiliApiClient.parseVideoRefLocally("【测试视频】 https://www.bilibili.com/video/BV1wkU5zDEcT?p=3&vd_source=xyz")
        assertNotNull(bvShare)
        assertEquals("BV1wkU5zDEcT", bvShare!!.bvid)
        assertEquals(3, bvShare.pageIndex)

        val avShare = BiliApiClient.parseVideoRefLocally("https://www.bilibili.com/video/av170001?p=2")
        assertNotNull(avShare)
        assertEquals("BV17x411w7KC", avShare!!.bvid)
        assertEquals(2, avShare.pageIndex)

        // Must NOT hijack merge_av2av_category into av2!
        val trap = BiliApiClient.parseVideoRefLocally("report_flow_data=merge_av2av_category&follow_av2av")
        assertNull(trap)

        // Short URL detection
        val shortText = "【超好看】 https://b23.tv/AbCdEfG"
        assertNull(BiliApiClient.parseVideoRefLocally(shortText))
        assertEquals("https://b23.tv/AbCdEfG", BiliApiClient.extractShortUrl(shortText))
        assertTrue(BiliApiClient.extractShortUrl("https://bili2233.cn/xyz123") == "https://bili2233.cn/xyz123")
    }

    @Test
    fun extractAuthCookiesCombinesSetCookieAndCrossDomainUrl() {
        val headers = listOf(
            "SESSDATA=abc%2C123; Path=/; Domain=.bilibili.com; HttpOnly",
            "bili_jct=csrf_token_999; Path=/; Domain=.bilibili.com",
        )
        val crossUrl = "https://passport.biligame.com/x/passport-login/web/crossDomain?DedeUserID=42&SESSDATA=fallback&sid=xyz123"
        val cookie = BiliApiClient.extractAuthCookies(headers, crossUrl)
        assertTrue(cookie.contains("SESSDATA=abc%2C123"))
        assertTrue(cookie.contains("bili_jct=csrf_token_999"))
        assertTrue(cookie.contains("DedeUserID=42"))
        assertTrue(cookie.contains("sid=xyz123"))
    }
}
