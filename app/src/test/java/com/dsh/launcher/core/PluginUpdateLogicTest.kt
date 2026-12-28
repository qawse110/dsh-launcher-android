package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginUpdateLogicTest {
    @Test fun semverOrdersCorePrereleaseAndBuildMetadata() {
        assertTrue(PluginUpdateLogic.npmHasUpdate("1.9.9", "1.10.0"))
        assertTrue(PluginUpdateLogic.npmHasUpdate("2.0.0-rc.1", "2.0.0"))
        assertTrue(PluginUpdateLogic.npmHasUpdate("2.0.0-beta.2", "2.0.0-beta.11"))
        assertTrue(PluginUpdateLogic.npmHasUpdate("2.0.0-alpha.9", "2.0.0-alpha.a"))
        assertFalse(PluginUpdateLogic.npmHasUpdate("2.0.0", "2.0.0+build.5"))
        assertFalse(PluginUpdateLogic.npmHasUpdate("2.0.0", "1.99.99"))
        assertFalse(PluginUpdateLogic.npmHasUpdate("2.0.0", "2.0.0-rc.9"))
        assertNull(PluginUpdateLogic.parseSemver("v2.0.0"))
        assertEquals(listOf(2, 0, 0), PluginUpdateLogic.parseSemver("2.0.0+build.5")?.let { listOf(it.major, it.minor, it.patch) })
    }

    @Test fun exactRegistryAndGitSpecsRejectRangesTargetsAndShellText() {
        assertTrue(PluginUpdateLogic.validNpmExactSpec("@liustack/modsearch", "6.0.0-rc.1+build.2"))
        assertFalse(PluginUpdateLogic.validNpmExactSpec("@liustack/modsearch", "^6.0.0"))
        assertFalse(PluginUpdateLogic.validNpmExactSpec("@liustack/modsearch", "latest"))
        assertFalse(PluginUpdateLogic.validNpmExactSpec("@liustack/modsearch", "6.0.0;rm"))
        assertFalse(PluginUpdateLogic.validNpmExactSpec("../../evil", "1.0.0"))
        assertFalse(PluginUpdateLogic.validNpmExactSpec("dshmarket", "1.0.0 and --x"))
        assertEquals("dshmarket@1.2.3", PluginUpdateLogic.npmExactSpec("dshmarket", "1.2.3"))
        assertNull(PluginUpdateLogic.npmExactSpec("other", "1.2.3;rm"))
        val sha = "0123456789abcdef0123456789abcdef01234567"
        assertEquals("github:yjh051108/dsh-advisor#" + sha, PluginUpdateLogic.gitExactSpec("yjh051108", "dsh-advisor", sha))
        assertNull(PluginUpdateLogic.gitExactSpec("yjh051108", "dsh-advisor", "main"))
        assertNull(PluginUpdateLogic.gitExactSpec("yjh051108", "dsh-advisor", sha.uppercase()))
    }

    @Test fun dependencySourceClassifiesNpmGithubAndLocalInput() {
        val npm = PluginUpdateLogic.dependencySource("dshmarket", "^1.88.5")
        assertEquals(PluginUpdateLogic.SourceKind.NPM, npm.kind)
        assertEquals("^1.88.5", npm.coordinate)
        val sha = "a".repeat(40)
        val pinned = PluginUpdateLogic.dependencySource("@yjh051108/dsh-advisor", "github:yjh051108/dsh-advisor#" + sha)
        assertEquals(PluginUpdateLogic.SourceKind.GITHUB, pinned.kind)
        assertEquals("yjh051108/dsh-advisor", pinned.coordinate)
        assertEquals(sha, pinned.pinnedCommit)
        val url = PluginUpdateLogic.dependencySource("tool", "git+https://github.com/Owner-1/repo.name.git#main")
        assertEquals("Owner-1/repo.name", url.coordinate)
        assertNull(url.pinnedCommit)
        assertEquals(PluginUpdateLogic.SourceKind.LOCAL, PluginUpdateLogic.dependencySource("local", "file:../x").kind)
        assertEquals(PluginUpdateLogic.SourceKind.LOCAL, PluginUpdateLogic.dependencySource("local", "workspace:*").kind)
        assertEquals(PluginUpdateLogic.SourceKind.UNSUPPORTED, PluginUpdateLogic.dependencySource("evil", "git+https://gitlab.com/x/y").kind)
        assertEquals(PluginUpdateLogic.SourceKind.UNSUPPORTED, PluginUpdateLogic.dependencySource("evil", "npm:other@1.0.0").kind)
        assertEquals(PluginUpdateLogic.SourceKind.UNSUPPORTED, PluginUpdateLogic.dependencySource("evil", "1.0.0;rm -rf /").kind)
    }

    @Test fun readsGithubCommitFromRootImporterLockfileOnly() {
        val sha = "0123456789abcdef0123456789abcdef01234567"
        val other = "fedcba9876543210fedcba9876543210fedcba98"
        val lock = """
            lockfileVersion: '9.0'
            importers:
              .:
                dependencies:
                  '@yjh051108/dsh-advisor':
                    specifier: github:yjh051108/dsh-advisor
                    version: github:yjh051108/dsh-advisor@$sha
                  dshmarket:
                    specifier: ^1.88.5
                    version: 1.88.5
                devDependencies:
                  ignored:
                    specifier: github:x/y
                    version: github:x/y@$other
            packages:
              github:yjh051108/dsh-advisor@$sha:
                resolution: {commit: $sha, repo: github.com/yjh051108/dsh-advisor, type: git}
        """.trimIndent()
        assertEquals(sha, PluginUpdateLogic.lockedGitCommit(lock, "@yjh051108/dsh-advisor"))
        assertNull(PluginUpdateLogic.lockedGitCommit(lock, "dshmarket"))
        assertNull(PluginUpdateLogic.lockedGitCommit(lock, "ignored"))
        assertNull(PluginUpdateLogic.lockedGitCommit("importers:\n  .:\n    dependencies:\n      bad:\n        version: &x github:a/b@$sha\n", "bad"))
        assertNull(PluginUpdateLogic.lockedGitCommit("", "@yjh051108/dsh-advisor"))
    }

    @Test fun gitUpdateComparesOnlyValidFullCommits() {
        val a = "a".repeat(40); val b = "b".repeat(40)
        assertTrue(PluginUpdateLogic.gitHasUpdate(a, b))
        assertFalse(PluginUpdateLogic.gitHasUpdate(a, a))
        assertFalse(PluginUpdateLogic.gitHasUpdate(null, b))
        assertFalse(PluginUpdateLogic.gitHasUpdate("main", b))
        assertFalse(PluginUpdateLogic.gitHasUpdate(a, "short"))
    }
}
