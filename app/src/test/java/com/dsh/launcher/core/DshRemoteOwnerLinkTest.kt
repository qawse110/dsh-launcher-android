package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DshRemoteOwnerLinkTest {
    @Test fun launchTokenUsesOnlyLastAllowedAnnouncement() {
        val log = "boot\nopen http://127.0.0.1:3080/?token=old-token_1\nnoise\n" +
            "listening http://127.0.0.1:3080/?token=New-Token_2==\u001b[0m trailing\n"
        assertEquals("New-Token_2==", DshFlow.extractWebLaunchToken(log))
        assertEquals("abc-DEF_9", DshFlow.extractWebLaunchToken("x /?token=abc-DEF_9\n"))
        assertNull(DshFlow.extractWebLaunchToken("no launch announcement"))
        assertNull(DshFlow.extractWebLaunchToken("latest /?token=\n"))
        assertEquals("a".repeat(128), DshFlow.extractWebLaunchToken("/?token=" + "a".repeat(200)))
    }

    @Test fun ownerLinkRequiresHttpsAndNonBlankToken() {
        assertEquals("https://100.75.56.41:3090/?token=synth-token", LanAccessRuntime.composeOwnerLink("https://100.75.56.41:3090/", "synth-token"))
        assertEquals("https://100.75.56.41:3090/?token=synth-token", LanAccessRuntime.composeOwnerLink("https://100.75.56.41:3090", "synth-token"))
        assertNull(LanAccessRuntime.composeOwnerLink("http://100.75.56.41:3090/", "synth-token"))
        assertNull(LanAccessRuntime.composeOwnerLink("https://100.75.56.41:3090/", " "))
        assertNull(LanAccessRuntime.composeOwnerLink(null, "synth-token"))
        assertNull(LanAccessRuntime.composeOwnerLink("https://100.75.56.41:3090/", null))
    }
}
