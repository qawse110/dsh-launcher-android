package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginUpdateManagerTest {
    private val pkg = "dshmarket"
    private val sha = "0123456789abcdef0123456789abcdef01234567"

    @Test fun npmPlanReResolvesExactLatestUsesActualRegistryAndOnlyCooldownOverride() {
        var calls = 0
        val plan = PluginUpdateManager.planNpmUpdate(pkg) { name ->
            calls++; PluginReleaseSource.NpmRelease(name, "2.0.0-rc.1+build.5", PluginReleaseSource.REGISTRY_OFFICIAL)
        }
        assertEquals(1, calls)
        assertEquals(pkg + "@2.0.0-rc.1+build.5", plan.target)
        assertEquals(listOf("add", pkg + "@2.0.0-rc.1+build.5", "--save-exact", "--registry=https://registry.npmjs.org"), plan.args)
        assertEquals(mapOf("pnpm_config_minimum_release_age" to "0"), plan.env)
        val all = (plan.args.joinToString(" ") + " " + plan.env.toString()).lowercase()
        for (forbidden in listOf("dangerouslyallowallbuilds", "ignore-scripts", "ignore_scripts", "allow-version", "accept-risk", "trust_policy", "trustpolicy", "block_exotic", "blockexotic", "allowbuilds")) {
            assertFalse("must not disable protection: " + forbidden, all.contains(forbidden))
        }
    }

    @Test fun npmPlanRejectsSpoofedNameVersionOrRegistry() {
        for (release in listOf(
            PluginReleaseSource.NpmRelease("other", "1.0.0", PluginReleaseSource.REGISTRY_OFFICIAL),
            PluginReleaseSource.NpmRelease(pkg, "1.0.0;rm", PluginReleaseSource.REGISTRY_OFFICIAL),
            PluginReleaseSource.NpmRelease(pkg, "latest", PluginReleaseSource.REGISTRY_OFFICIAL),
            PluginReleaseSource.NpmRelease(pkg, "1.0.0", "https://evil.example"),
        )) {
            assertTrue(runCatching { PluginUpdateManager.planNpmUpdate(pkg) { release } }.isFailure)
        }
    }

    @Test fun githubPlanPinsFullShaAndDoesNotSetCooldownEnv() {
        val plan = PluginUpdateManager.planGithubUpdate("advisor", "owner/repo") { PluginReleaseSource.GitRelease("owner/repo", sha) }
        assertEquals(listOf("add", "github:owner/repo#$sha"), plan.args)
        assertEquals(emptyMap<String, String>(), plan.env)
        assertTrue(runCatching { PluginUpdateManager.planGithubUpdate("advisor", "owner/repo") { PluginReleaseSource.GitRelease("owner/repo", "main") } }.isFailure)
        assertTrue(runCatching { PluginUpdateManager.planGithubUpdate("advisor", "owner/repo") { PluginReleaseSource.GitRelease("other/repo", sha) } }.isFailure)
    }

    @Test fun sequentialRunnerContinuesAfterFailureAndReportsTruth() {
        val one = PluginUpdateLogic.DependencySource(PluginUpdateLogic.SourceKind.NPM, "one")
        val two = PluginUpdateLogic.DependencySource(PluginUpdateLogic.SourceKind.NPM, "two")
        val bad = PluginUpdateLogic.DependencySource(PluginUpdateLogic.SourceKind.GITHUB, "three")
        val ran = ArrayList<String>()
        val logs = ArrayList<String>()
        val results = PluginUpdateManager.runSelected(listOf(one, two, bad), runner = { plan, _ -> ran.add(plan.packageName); if (plan.packageName == "two") 1 else 0 }, onLog = { logs.add(it) },
            planner = { target ->
                if (target.packageName == "three") error("GitHub offline")
                PluginUpdateManager.Plan(target.packageName, target.packageName + "@1.2.3", listOf("add", target.packageName + "@1.2.3"), PluginUpdateManager.cooldownOnlyEnv())
            })
        assertEquals(listOf("one", "two"), ran)
        assertEquals(listOf("one" to true, "two" to false, "three" to false), results)
        assertTrue(logs.any { it.contains("三个") || it.contains("three") && it.contains("GitHub offline") })
        assertTrue(logs.any { it.contains("two") && it.contains("失败") })
    }
}
