package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DshPwaLaunchBridgeTest {
    private val canonical = "100.75.56.41:3090"
    private val bridge = DshPwaLaunchBridge(canonical)

    private fun classify(raw: String): DshPwaLaunchBridge.Action? =
        bridge.classify(MagpieRemoteHttpsProxy.Request.parse(raw.toByteArray(Charsets.ISO_8859_1))!!)

    private fun request(target: String = "/", site: String = "cross-site", extra: String = "") =
        "GET $target HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Site: $site\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\n$extra\r\n"

    @Test fun onlyCrossSiteRootNavigationAndSameOriginReservedRetryAreAccepted() {
        assertEquals(DshPwaLaunchBridge.Action.BOUNCE, classify(request()))
        assertEquals(DshPwaLaunchBridge.Action.BOUNCE, classify(request(extra = "Origin: https://100.75.56.41:3090\r\n")))
        assertEquals(DshPwaLaunchBridge.Action.BOUNCE, classify(request(site = "cross-site", extra = "Origin: https://100.75.56.41:3090\r\n")))
        assertEquals(DshPwaLaunchBridge.Action.RESUME, classify(request(target = DshPwaLaunchBridge.RESUME_TARGET, site = "same-origin")))
        assertNull(classify(request(target = DshPwaLaunchBridge.RESUME_TARGET)))
        assertNull(classify(request(site = "same-origin")))
        assertNull(classify(request(extra = "Origin: null\r\n")))
        assertNull(classify(request(extra = "Origin: https://evil.example\r\n")))
        assertNull(classify(request(target = "/?token=x")))
        assertNull(classify(request(extra = "Content-Length: 0\r\n")))
    }

    @Test fun duplicateOrDifferentAuthoritySecurityHeadersFailClosed() {
        assertNull(classify(request(extra = "Host: $canonical\r\n")))
        assertNull(classify(request(extra = "Sec-Fetch-Site: same-origin\r\n")))
        assertNull(classify(request().replace("Host: $canonical", "Host: 100.75.56.41:3091")))
        assertNull(classify(request().replace("Sec-Fetch-Mode: navigate", "Sec-Fetch-Mode: no-cors")))
        assertNull(classify(request().replace("Sec-Fetch-Dest: document", "Sec-Fetch-Dest: empty").replace("GET /", "POST /")))
    }
}
