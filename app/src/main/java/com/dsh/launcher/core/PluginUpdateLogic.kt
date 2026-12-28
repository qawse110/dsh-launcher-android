package com.dsh.launcher.core

import java.util.Locale

/** 预装/插件更新的纯规则：SemVer、来源识别、锁文件提交读取与严格规格校验，不触碰网络或文件系统。 */
object PluginUpdateLogic {
    enum class SourceKind { NPM, GITHUB, LOCAL, UNSUPPORTED }

    data class DependencySource(
        val kind: SourceKind,
        val packageName: String,
        val coordinate: String = "",
        val pinnedCommit: String? = null,
        val reason: String = "",
    ) {
        val isGithub: Boolean get() = kind == SourceKind.GITHUB
        val isNpm: Boolean get() = kind == SourceKind.NPM
    }

    data class SemVer(val major: Int, val minor: Int, val patch: Int, val pre: List<String>, val raw: String) : Comparable<SemVer> {
        override fun compareTo(other: SemVer): Int {
            val core = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
            if (core != 0) return core
            if (pre.isEmpty() && other.pre.isEmpty()) return 0
            if (pre.isEmpty()) return 1
            if (other.pre.isEmpty()) return -1
            val n = minOf(pre.size, other.pre.size)
            for (i in 0 until n) {
                val a = pre[i]; val b = other.pre[i]
                val an = a.toIntOrNull(); val bn = b.toIntOrNull()
                val c = when {
                    an != null && bn != null -> an.compareTo(bn)
                    an != null -> -1
                    bn != null -> 1
                    else -> a.compareTo(b)
                }
                if (c != 0) return c
            }
            return pre.size.compareTo(other.pre.size)
        }
    }

    private val SEMVER = Regex("^([0-9]+)\\.([0-9]+)\\.([0-9]+)(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?$")
    private val PACKAGE_NAME = Regex("^(?:@[a-z0-9][a-z0-9._-]*/)?[a-z0-9][a-z0-9._-]*$")
    private val GIT_SHA = Regex("^[0-9a-f]{40}$")
    private val OWNER = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$")
    private val REPO = Regex("^[A-Za-z0-9._-]{1,100}$")

    fun parseSemver(raw: String): SemVer? {
        val s = raw.trim()
        val m = SEMVER.matchEntire(s) ?: return null
        val a = m.groupValues[1].toIntOrNull() ?: return null
        val b = m.groupValues[2].toIntOrNull() ?: return null
        val c = m.groupValues[3].toIntOrNull() ?: return null
        val pre = m.groupValues[4].takeIf { it.isNotEmpty() }?.split('.') ?: emptyList()
        return SemVer(a, b, c, pre, s)
    }

    fun validPackageName(name: String): Boolean = name.length <= 214 && PACKAGE_NAME.matches(name)

    fun validNpmExactSpec(packageName: String, version: String): Boolean =
        validPackageName(packageName) && parseSemver(version)?.raw == version && version == version.trim()

    fun validGitSpec(spec: String, expectedSlug: String): Boolean {
        val parsed = parseGitSpec(spec) ?: return false
        return parsed.slug == expectedSlug && parsed.commit != null
    }

    fun validGitSha(sha: String): Boolean = GIT_SHA.matches(sha)

    data class GitSpec(val owner: String, val repo: String, val ref: String?) {
        val slug: String get() = owner + "/" + repo
        val commit: String? get() = ref?.takeIf { validGitSha(it) }
    }

    private fun validOwnerRepo(owner: String, repo: String): Boolean = OWNER.matches(owner) && REPO.matches(repo) && repo != "." && repo != ".."

    fun parseGithubFromSpec(rawSpec: String): GitSpec? {
        val raw = rawSpec.trim()
        var body: String = when {
            raw.startsWith("github:", ignoreCase = true) -> raw.substringAfter(':')
            raw.startsWith("git+https://github.com/", ignoreCase = true) -> raw.substringAfter("github.com/", "")
            raw.startsWith("git+ssh://git@github.com/", ignoreCase = true) -> raw.substringAfter("github.com/", "")
            raw.startsWith("https://github.com/", ignoreCase = true) -> raw.substringAfter("github.com/", "")
            raw.startsWith("git@github.com:", ignoreCase = true) -> raw.substringAfter("git@github.com:")
            else -> null
        } ?: return null
        val hash = body.indexOf('#')
        var ref: String? = null
        if (hash >= 0) { ref = body.substring(hash + 1).trim(); body = body.substring(0, hash) }
        else if (raw.startsWith("github:", ignoreCase = true)) {
            // pnpm-lock 的已解析 Git 版本写作 github:owner/repo@<40hex>。
            val at = body.lastIndexOf('@')
            if (at > body.lastIndexOf('/')) { ref = body.substring(at + 1).trim(); body = body.substring(0, at) }
        }
        body = body.substringBefore('?').trimEnd('/')
        val seg = body.split('/')
        if (seg.size != 2) return null
        val owner = seg[0].trim()
        val repo = seg[1].removeSuffix(".git")
        if (!validOwnerRepo(owner, repo)) return null
        if (ref != null && (ref.isEmpty() || !Regex("^[0-9A-Za-z._/-]{1,100}$").matches(ref))) return null
        return GitSpec(owner, repo, ref)
    }

    private fun parseGitSpec(spec: String): GitSpec? {
        if (!spec.startsWith("github:")) return null
        return parseGithubFromSpec(spec)?.takeIf { it.commit != null }
    }

    fun dependencySource(packageName: String, spec: String): DependencySource {
        val s = spec.trim()
        val lower = s.lowercase(Locale.US)
        if (lower.startsWith("file:") || lower.startsWith("link:") || lower.startsWith("workspace:") || lower.startsWith("portal:") || s.startsWith("/") || s.startsWith("./") || s.startsWith("../")) {
            return DependencySource(SourceKind.LOCAL, packageName, reason = "本地/随包来源，不跟 npm 更新")
        }
        if (lower.startsWith("github:") || lower.startsWith("git+https://github.com/") || lower.startsWith("git+ssh://git@github.com/") || lower.startsWith("https://github.com/") || lower.startsWith("git@github.com:")) {
            val g = parseGithubFromSpec(s)
            return if (g == null) DependencySource(SourceKind.UNSUPPORTED, packageName, reason = "GitHub 地址格式不受支持")
            else DependencySource(SourceKind.GITHUB, packageName, coordinate = g.slug, pinnedCommit = g.commit)
        }
        val bad = s.isEmpty() || s.any { it.isWhitespace() || it in "; &|$()><" || it == '\u0060' }
        if (lower.startsWith("git+") || lower.startsWith("git://") || lower.startsWith("ssh:") || lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("npm:")) {
            return DependencySource(SourceKind.UNSUPPORTED, packageName, reason = "非 GitHub/标准 npm registry 来源")
        }
        if (!validPackageName(packageName) || bad) return DependencySource(SourceKind.UNSUPPORTED, packageName, reason = "npm 依赖名或规格不安全")
        return DependencySource(SourceKind.NPM, packageName, coordinate = s)
    }

    /**
     * 从 pnpm-lock.yaml 的根 importer dependencies 条目读取 Git 依赖的已解析提交。
     * 只解析 indentation 与固定键，不把任意 YAML 标签/别名/锚点当作可信数据。
     */
    fun lockedGitCommit(lockText: String, packageName: String): String? {
        var inRoot = false
        var inDeps = false
        var depsIndent = -1
        var currentName: String? = null
        var currentIndent = -1
        var versionRaw: String? = null
        fun foundCommit(): String? {
            if (currentName != packageName) return null
            val text = versionRaw ?: return null
            val g = parseGithubFromSpec(text) ?: return null
            return g.commit
        }
        for (raw in lockText.lineSequence()) {
            if (raw.isBlank() || raw.trimStart().startsWith("#")) continue
            val indent = raw.indexOfFirst { !it.isWhitespace() }
            val body = raw.trimEnd().substring(indent)
            if (body.trimStart().startsWith("&") || body.trimStart().startsWith("*") || body.trimStart().startsWith("!!") || body.contains(" &")) {
                if (inRoot) return null
                continue
            }
            if (indent == 0) {
                foundCommit()?.let { return it }
                inRoot = body == "importers:"; inDeps = false; currentName = null; depsIndent = -1; continue
            }
            if (!inRoot) continue
            if (indent == 2) {
                foundCommit()?.let { return it }
                inDeps = false; currentName = null
                continue
            }
            if (indent == 4) {
                foundCommit()?.let { return it }
                currentName = null; versionRaw = null; inDeps = body == "dependencies:"; depsIndent = if (inDeps) indent else -1
                continue
            }
            if (inDeps && indent > depsIndent) {
                if (currentName == null || indent <= currentIndent) {
                    foundCommit()?.let { return it }
                    if (!body.endsWith(":") || body.contains(": ")) continue
                    val key = unquoteYamlKey(body.dropLast(1)) ?: continue
                    currentName = key; currentIndent = indent; versionRaw = null
                } else {
                    val t = body.trim()
                    if (t.startsWith("version:")) versionRaw = unquoteYamlScalar(t.substringAfter(':').trim())
                }
            }
        }
        return foundCommit()
    }

    private fun unquoteYamlKey(k: String): String? {
        val s = k.trim()
        if (s.length >= 2 && ((s.first() == '\'' && s.last() == '\'') || (s.first() == '"' && s.last() == '"'))) return s.substring(1, s.length - 1)
        if (s.isEmpty() || s.contains(' ') || s.startsWith("-") || s.contains('[') || s.contains('{')) return null
        return s
    }
    private fun unquoteYamlScalar(v: String): String {
        val s = v.trim()
        if (s.length >= 2 && ((s.first() == '\'' && s.last() == '\'') || (s.first() == '"' && s.last() == '"'))) return s.substring(1, s.length - 1)
        return s
    }

    fun npmHasUpdate(installedRaw: String, latestRaw: String): Boolean {
        val installed = parseSemver(installedRaw) ?: return false
        val latest = parseSemver(latestRaw) ?: return false
        return latest > installed
    }

    fun gitHasUpdate(installedCommit: String?, latestCommit: String?): Boolean =
        installedCommit != null && latestCommit != null && validGitSha(installedCommit) && validGitSha(latestCommit) && installedCommit != latestCommit

    fun npmExactSpec(packageName: String, latestVersion: String): String? =
        if (validNpmExactSpec(packageName, latestVersion)) packageName + "@" + latestVersion else null

    fun gitExactSpec(owner: String, repo: String, commit: String): String? {
        if (!validOwnerRepo(owner, repo) || !validGitSha(commit)) return null
        return "github:" + owner + "/" + repo + "#" + commit
    }
}
