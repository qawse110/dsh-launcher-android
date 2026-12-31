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
        val line = "\u001B[32mReady\u001B[0m: http://127.0.0.1:$port/?k=$fakeSecret"
        assertEquals("http://127.0.0.1:$port/?k=$fakeSecret", MagpieWebLauncher.extractReadyUrl(line, port))
    }

    @Test fun `extract accepts localhost and strips surrounding punctuation`() {
        val line = "Open http://localhost:$port/?k=$fakeSecret)."
        assertEquals("http://localhost:$port/?k=$fakeSecret", MagpieWebLauncher.extractReadyUrl(line, port))
    }

    @Test fun `extract rejects other ports wildcard and external hosts`() {
        assertEquals(null, MagpieWebLauncher.extractReadyUrl("http://127.0.0.1:43220/?k=$fakeSecret", port))
        assertEquals(null, MagpieWebLauncher.extractReadyUrl("http://0.0.0.0:$port/?k=$fakeSecret", port))
        assertEquals(null, MagpieWebLauncher.extractReadyUrl("https://evil.example:$port/?k=$fakeSecret", port))
        assertEquals(null, MagpieWebLauncher.extractReadyUrl("no local server yet", port))
    }

    @Test fun authenticatedLinkRequiresKeyAndExactThisRunLoopback() {
        val good = "http://127.0.0.1:$port/?k=$fakeSecret"
        assertEquals(good, MagpieWebLauncher.extractAuthenticatedUrl("\u001B[32m$good\u001B[0m\n", port))
        assertEquals("http://localhost:$port/?k=$fakeSecret", MagpieWebLauncher.extractAuthenticatedUrl("open http://localhost:$port/?k=$fakeSecret).", port))
        // Startup log with env key deliberately has no key: must never become the WebView URL.
        assertEquals(null, MagpieWebLauncher.extractAuthenticatedUrl("ready http://127.0.0.1:$port/", port))
        assertEquals(null, MagpieWebLauncher.extractAuthenticatedUrl("http://127.0.0.1:$port/?token=$fakeSecret", port))
        assertEquals(null, MagpieWebLauncher.extractAuthenticatedUrl("http://127.0.0.1:$port/?k=", port))
        assertEquals(null, MagpieWebLauncher.extractAuthenticatedUrl("http://127.0.0.1:$port/?k=short", port))
        assertEquals(null, MagpieWebLauncher.extractAuthenticatedUrl("http://127.0.0.1:$port/?k=bad@badbadbadbadbad", port))
    }

    @Test fun authenticatedLinkRejectsWrongOriginSchemePortOrControlCharacters() {
        val secret = "fake-session-key_DO_NOT_LOG-0123456789"
        for (bad in listOf(
            "http://127.0.0.1:43220/?k=$secret",
            "http://127.0.0.2:$port/?k=$secret",
            "http://0.0.0.0:$port/?k=$secret",
            "http://evil.example:$port/?k=$secret",
            "https://127.0.0.1:$port/?k=$secret",
            "http://127.0.0.1:$port/sign-in?next=1",
            "not a url",
        )) assertEquals("must reject: " + bad.replace(secret, "<secret>"), null, MagpieWebLauncher.extractAuthenticatedUrl(bad, port))
        // A decoy external URL first must not prevent finding the official local authenticated link.
        val mixed = "warning https://evil.example/?k=$secret\nlink http://127.0.0.1:$port/?k=$secret"
        assertEquals("http://127.0.0.1:$port/?k=$secret", MagpieWebLauncher.extractAuthenticatedUrl(mixed, port))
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
