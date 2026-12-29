package com.dsh.launcher.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CatalogLaterInstallTest {
    private val mod = PreinstallCatalog.find("@liustack/modsearch")!!
    private val advisor = PreinstallCatalog.find("@yjh051108/dsh-advisor")!!

    @Before fun clearStore() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("preinstall_plugins_v1", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun missingCatalogIsDerivedFromLiveDependenciesNotSkipHistory() {
        assertEquals(PreinstallCatalog.plugins, PreinstallCatalog.missingFrom(emptyList()))
        val installed = listOf("dsh-context", "not-in-catalog", "@deepseek-ai/dsh-base", "dshmarket")
        val missing = PreinstallCatalog.missingFrom(installed)
        assertEquals(17, missing.size)
        assertTrue(missing.none { it.packageName == "dsh-context" || it.packageName == "dshmarket" })
        assertEquals("@liustack/modsearch", missing.first().packageName)
        // 卸载后只是从当前依赖集合移除，目录项自然重新出现。
        assertEquals(18, PreinstallCatalog.missingFrom(listOf("dshmarket")).size)
        assertEquals(19, PreinstallCatalog.missingFrom(emptyList()).size)
    }

    @Test fun sharedPlannerResolvesExactLatestNpmWithWhitelistedRegistry() {
        val plan = PreinstallManager.planCatalogInstall(mod, { name ->
            assertEquals(mod.packageName, name)
            PluginReleaseSource.NpmRelease(name, "9.8.7-rc.1+build.2", PluginReleaseSource.REGISTRY_MIRROR)
        }, { throw AssertionError("GitHub resolver must not run for npm item") })
        assertEquals("@liustack/modsearch@9.8.7-rc.1+build.2", plan.spec)
        assertEquals(PluginReleaseSource.REGISTRY_MIRROR, plan.registry)
        assertEquals("registry-latest", plan.sourceNote)
        val official = PreinstallManager.planCatalogInstall(mod, { PluginReleaseSource.NpmRelease(it, "9.8.7", PluginReleaseSource.REGISTRY_OFFICIAL) }, { throw AssertionError() })
        assertEquals(PluginReleaseSource.REGISTRY_OFFICIAL, official.registry)
    }

    @Test fun sharedPlannerRejectsRangesWrongRegistryAndDirectoryTampering() {
        fun expectBad(block: () -> Unit) {
            var failed = false
            try { block() } catch (_: PreinstallManager.CatalogInstallException) { failed = true }
            assertTrue("expected CatalogInstallException", failed)
        }
        expectBad { PreinstallManager.planCatalogInstall(mod, { PluginReleaseSource.NpmRelease(it, "latest", PluginReleaseSource.REGISTRY_OFFICIAL) }, { throw AssertionError() }) }
        expectBad { PreinstallManager.planCatalogInstall(mod, { PluginReleaseSource.NpmRelease(it, "1.2.3;id", PluginReleaseSource.REGISTRY_OFFICIAL) }, { throw AssertionError() }) }
        expectBad { PreinstallManager.planCatalogInstall(mod, { PluginReleaseSource.NpmRelease(it, "1.2.3", "https://evil.example") }, { throw AssertionError() }) }
        expectBad { PreinstallManager.planCatalogInstall(mod, { PluginReleaseSource.NpmRelease("other-package", "1.2.3", PluginReleaseSource.REGISTRY_OFFICIAL) }, { throw AssertionError() }) }
        expectBad { PreinstallManager.planCatalogInstall(mod.copy(title = "被篡改"), { PluginReleaseSource.NpmRelease(it, "1.2.3", PluginReleaseSource.REGISTRY_OFFICIAL) }, { throw AssertionError() }) }
    }

    @Test fun sharedPlannerResolvesFullGithubShaAndRejectsWrongRepoOrShortCommit() {
        val sha = "0123456789abcdef0123456789abcdef01234567"
        val plan = PreinstallManager.planCatalogInstall(advisor, { throw AssertionError("npm resolver must not run for GitHub item") }, { slug ->
            assertEquals("yjh051108/dsh-advisor", slug)
            PluginReleaseSource.GitRelease(slug, sha)
        })
        assertEquals("github:yjh051108/dsh-advisor#$sha", plan.spec)
        assertEquals(null, plan.registry)
        assertTrue(plan.sourceNote.contains("默认分支"))
        var failed = false
        try { PreinstallManager.planCatalogInstall(advisor, { throw AssertionError() }, { PluginReleaseSource.GitRelease(it, "abc123") }) } catch (_: PreinstallManager.CatalogInstallException) { failed = true }
        assertTrue(failed)
        failed = false
        try { PreinstallManager.planCatalogInstall(advisor, { throw AssertionError() }, { PluginReleaseSource.GitRelease("attacker/repo", sha) }) } catch (_: PreinstallManager.CatalogInstallException) { failed = true }
        assertTrue(failed)
    }

    @Test fun manualInstallSuccessReconcilesPendingAndReportWithoutReplayingNotice() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val initial = listOf(PreinstallResult("dsh-context", PreinstallStatus.FAILED), PreinstallResult("dshmarket", PreinstallStatus.FAILED))
        PreinstallStore.setPending(ctx, listOf("dsh-context", "dshmarket"))
        PreinstallStore.recordRun(ctx, initial)
        assertTrue(PreinstallStore.hasNotice(ctx))
        PreinstallStore.markInstalled(ctx, "dshmarket")
        assertEquals(listOf("dsh-context"), PreinstallStore.pending(ctx))
        val report = PreinstallStore.peekReport(ctx).associate { it.packageName to it.status }
        assertEquals(PreinstallStatus.INSTALLED, report["dshmarket"])
        assertEquals(PreinstallStatus.FAILED, report["dsh-context"])
        assertTrue("existing notice flag preserved; markInstalled must not create another", PreinstallStore.hasNotice(ctx))
        assertNotNull(PreinstallStore.consumeNotice(ctx))
        assertFalse(PreinstallStore.hasNotice(ctx))
        PreinstallStore.markInstalled(ctx, "dshmarket")
        assertFalse(PreinstallStore.hasNotice(ctx))
        PreinstallStore.markInstalled(ctx, "not-in-catalog")
        assertEquals(listOf("dsh-context"), PreinstallStore.pending(ctx))
    }

    @Test fun codecAddsKnownInstalledResultAndIgnoresUnknown() {
        val updated = PreinstallCodec.withInstalled(listOf(PreinstallResult("dshmarket", PreinstallStatus.FAILED)), "dsh-context")
        assertEquals(listOf("dsh-context", "dshmarket"), updated.map { it.packageName })
        assertEquals(PreinstallStatus.INSTALLED, updated.first { it.packageName == "dsh-context" }.status)
        assertEquals(PreinstallStatus.FAILED, updated.first { it.packageName == "dshmarket" }.status)
        val unchanged = PreinstallCodec.withInstalled(updated, "evil")
        assertEquals(updated, unchanged)
    }
}
