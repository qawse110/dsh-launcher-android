package com.dsh.launcher.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlCommandsTest {
    @Test fun validatesPackageAndBuildsParameterizedPrivilegedCommands() {
        assertEquals("com.example.app", ControlCommands.packageName("com.example.app"))
        assertEquals("input tap 100 200", ControlCommands.tap(100, 200))
        assertEquals("input swipe 1 2 30 40 800", ControlCommands.swipe(1, 2, 30, 40, 800))
        assertEquals("input keyevent KEYCODE_HOME", ControlCommands.key(ControlCommands.globalKeyName("home")))
        assertEquals("monkey -p com.example.app -c android.intent.category.LAUNCHER 1", ControlCommands.launch("com.example.app"))
        assertEquals("am force-stop com.example.app", ControlCommands.forceStop("com.example.app"))
        for (bad in listOf("com.a;reboot", "com.a && id", "../foo", "")) {
            assertTrue(runCatching { ControlCommands.packageName(bad) }.isFailure)
        }
        assertTrue(runCatching { ControlCommands.key("HOME;reboot") }.isFailure)
    }

    @Test fun asciiTypingQuotesSafelyAndRejectsUnicodeOrControl() {
        assertEquals("input text 'hello'", ControlCommands.textAscii("hello world".replace(" world", "")))
        assertEquals("input text 'a'\\''b c'", ControlCommands.textAscii("a'b c"))
        assertTrue(runCatching { ControlCommands.textAscii("输入中文") }.exceptionOrNull() is ControlError)
        assertTrue(runCatching { ControlCommands.textAscii("a\nb") }.isFailure)
    }

    @Test fun shortcutsAndDurationAreBounded() {
        assertEquals("KEYCODE_APP_SWITCH", ControlCommands.globalKeyName("recents"))
        assertEquals("KEYCODE_VOLUME_DOWN", ControlCommands.globalKeyName("volume_down"))
        assertEquals("KEYCODE_CUSTOM_1", ControlCommands.globalKeyName("KEYCODE_CUSTOM_1"))
        assertEquals(60000L, ControlCommands.duration(999999L))
        assertEquals(1L, ControlCommands.duration(-5L))
        assertEquals("input swipe 0 0 0 0 60000", ControlCommands.longPress(0, 0, 999999L))
    }
}
