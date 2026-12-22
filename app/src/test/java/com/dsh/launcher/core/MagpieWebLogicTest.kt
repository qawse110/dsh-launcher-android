package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Magpie 配置网页输出的纯逻辑：只保留指定回环端口地址在内存，任何日志/失败信息必须脱敏。 */
class MagpieWebLogicTest {
    private val port = 43219
    private val fakeSecret = "fake-session-key_DO_NOT_LOG-0123456789"

    @Test fun `ready line extracts only this run loopback URL`() {
        val line = "\u001B[32mReady\u001B[0m: http://127.0.0.1:$port/?key=$fakeSecret"
        assertEquals("http://127.0.0.1:$port/?key=$fakeSecret", MagpieWebLauncher.extractReadyUrl(line, port))
    }

    @Test fun `extract accepts localhost and strips surrounding punctuation`() {
        val line = "Open http://localhost:$port/?key=$fakeSecret)."
        assertEquals("http://localhost:$port/?key=$fakeSecret", MagpieWebLauncher.extractReadyUrl(line, port))
    }

    @Test fun `extract rejects other ports wildcard and external hosts`() {
        assertEquals(null, MagpieWebLauncher.extractReadyUrl("http://127.0.0.1:43220/?key=$fakeSecret", port))
        assertEquals(null, MagpieWebLauncher.extractReadyUrl("http://0.0.0.0:$port/?key=$fakeSecret", port))
        assertEquals(null, MagpieWebLauncher.extractReadyUrl("https://evil.example:$port/?key=$fakeSecret", port))
        assertEquals(null, MagpieWebLauncher.extractReadyUrl("no local server yet", port))
    }

    @Test fun `sanitized output never contains URL or token literals`() {
        val urlLine = "\u001B[36mMagpie ready\u001B[0m at http://127.0.0.1:$port/sign-in?key=$fakeSecret&token=another-secret-value"
        val cleanUrl = MagpieWebLauncher.sanitizeOutputLine(urlLine)
        assertFalse(cleanUrl.contains(fakeSecret))
        assertFalse(cleanUrl.contains("another-secret-value"))
        assertFalse(cleanUrl.contains("127.0.0.1:$port"))
        assertTrue(cleanUrl.contains("<local-url-redacted>"))
        assertTrue(cleanUrl.contains("Magpie ready"))
    }

    @Test fun `sanitized output redacts standalone env assignments and bearer-like tokens`() {
        val text = "failed MAGPIE_WEB_KEY=$fakeSecret key=short-visible? token: abcdefgh12345678"
        val clean = MagpieWebLauncher.sanitizeOutputLine(text)
        assertFalse(clean.contains(fakeSecret))
        assertFalse(clean.contains("abcdefgh12345678"))
        assertTrue(clean.contains("<redacted>"))
    }

    @Test fun `sanitizer bounds output length`() {
        assertEquals(240, MagpieWebLauncher.sanitizeOutputLine("x".repeat(1000)).length)
    }
}
