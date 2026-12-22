package com.dsh.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubpageUiModelsTest {
    @Test fun `console follows while at bottom`() {
        assertTrue(ConsoleScrollModel.shouldFollow(maxScroll = 1000, scrollY = 1000, slopPx = 32))
        assertTrue(ConsoleScrollModel.shouldFollow(maxScroll = 1000, scrollY = 970, slopPx = 32))
    }

    @Test fun `console stays put when reading older output`() {
        assertFalse(ConsoleScrollModel.shouldFollow(maxScroll = 1000, scrollY = 200, slopPx = 32))
    }

    @Test fun `console short content needs no scroll and negative slop is clamped`() {
        assertTrue(ConsoleScrollModel.shouldFollow(maxScroll = -40, scrollY = 0, slopPx = 32))
        assertTrue(ConsoleScrollModel.shouldFollow(maxScroll = 0, scrollY = 0, slopPx = -10))
        assertFalse(ConsoleScrollModel.shouldFollow(maxScroll = 100, scrollY = 0, slopPx = -10))
    }

    @Test fun `builtin plugin titles are friendly`() {
        assertEquals("状态桥接", PluginDisplay.title("dsh-status-bridge"))
        assertEquals("网络代理", PluginDisplay.title("dsh-net-proxy"))
        assertEquals("路由预设", PluginDisplay.title("router-preset"))
        assertEquals("移动端适配", PluginDisplay.title("dsh-web-mobile"))
        assertEquals("移动端适配", PluginDisplay.title("dsh-mobile-nav"))
        assertEquals("移动端适配", PluginDisplay.title("@dsh-external/dsh-mobile-nav"))
    }

    @Test fun `advisor presentation patch has a friendly title for both identifiers`() {
        assertEquals("顾问移动端补丁", PluginDisplay.title("dsh-advisor-mobile-patch"))
        assertEquals("顾问移动端补丁", PluginDisplay.title("@dsh-external/dsh-advisor-mobile-patch"))
    }

    @Test fun `preinstall packages reuse catalog titles and unknown ids stay visible`() {
        assertEquals("上下文洞察", PluginDisplay.title("dsh-context"))
        assertEquals("联网搜索", PluginDisplay.title("@liustack/modsearch"))
        assertEquals("some-community-plugin", PluginDisplay.title("some-community-plugin"))
    }
}
