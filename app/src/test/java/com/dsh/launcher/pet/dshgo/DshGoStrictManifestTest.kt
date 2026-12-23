package com.dsh.launcher.pet.dshgo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DshGoStrictManifestTest {
    private fun good(): String = String(DshGoTestPacks.manifest(), Charsets.UTF_8)
    private fun accepts(json: String): Boolean = try {
        DshGoManifestParser.parse(json.toByteArray(Charsets.UTF_8)); true
    } catch (_: DshGoPetException) { false }

    @Test fun authoredValidImportIsAcceptedAndOptionalMetadataIsOptional() {
        assertEquals("test-pet", DshGoManifestParser.parse(DshGoTestPacks.manifest()).id)
        assertTrue(accepts(good()))
        // 作者/许可/来源是市场字段，本地最小包允许没有这些声明。
        val local = """{"schema":1,"id":"a-b","canvas":{"w":2,"h":2},"contentBox":{"x":0,"y":0,"w":2,"h":2},"animations":{"idle":{"sheet":"cat.png","frameW":2,"frameH":2,"cols":1,"box":{"x":0,"y":0,"w":2,"h":2},"frames":[{"i":0,"ms":100}]}},"states":{"idle":["idle"]}}"""
        assertTrue(accepts(local))
    }

    @Test fun authoredInvalidJsonSyntaxAndDuplicateKeysRejected() {
        val g = good()
        assertTrue(!accepts(g.dropLast(1)))
        assertTrue(!accepts(g.replace("\"schema\":1,", "\"schema\":1,\"schema\":1,")))
        assertTrue(!accepts("\uFEFF" + g))
        assertTrue(!accepts(g.replace("测试团子", "测试\u0001团子")))
        assertTrue(!accepts(g.replace("\"w\":2", "\"w\":NaN")))
        assertTrue(!accepts(g.replace("\"w\":2", "\"w\":2.5")))
    }

    @Test fun authoredUnknownStateReferencesRejected() {
        val g = good()
        assertTrue(!accepts(g.replace("[\"idle\"]", "[\"missing-animation\"]", ignoreCase = false)))
        assertTrue(!accepts(g.replace("\"working\":[\"idle\"]", "\"working\":[\"ghost\"]")))
        assertTrue(!accepts(g.replace("\"states\":{", "\"states\":{\"idle\":[],")))
        assertTrue(!accepts(g.dropLast(1) + ",\"roam\":{\"anim\":\"ghost\"}}"))
    }
}
