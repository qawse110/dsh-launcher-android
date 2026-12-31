package com.dsh.launcher.control

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ControlPluginContractTest {
    private fun projectFile(rel: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidates = listOf(File(dir, rel), File(dir, "app/$rel"))
            candidates.firstOrNull { it.isFile }?.let { return it }
            dir = dir.parentFile
        }
        error("missing project file: " + rel)
    }
    private fun asset(name: String) = projectFile("src/main/assets/extra-plugins/dsh-android-control/" + name).readText()

    @Test fun bundledManifestAndRegistrationContractStayInSync() {
        val pkg = asset("package.json")
        assertTrue(pkg.contains("\"name\": \"@dsh-external/dsh-android-control\""))
        assertTrue(pkg.contains("\"type\": \"module\""))
        assertTrue(pkg.contains("\"main\": \"lib/index.js\""))
        assertTrue(asset("cordis.patch.yml").contains("id: dsh-android-control"))
        val installer = projectFile("src/main/assets/install-dsh.mjs").readText()
        assertTrue(installer.contains("'dsh-android-control'"))
        assertTrue(installer.contains("'@dsh-external/dsh-android-control'"))
        val manager = projectFile("src/main/java/com/dsh/launcher/ui/PluginManagerActivity.kt").readText()
        assertTrue(manager.contains("\"dsh-android-control\""))
        val index = asset("lib/index.js")
        assertTrue(index.contains("name: 'phone_run_code'"))
        assertTrue("Cordis tools service injection missing", index.contains("export const inject = ['tools']"))
        assertTrue(index.contains("ctx.tools.register(tool)"))
        assertTrue(index.contains("phone_run_code"))
        // No control password/token is hardcoded into plugin assets.
        assertFalse(index.contains("sessionToken = '") || index.contains("token = '"))
        assertTrue(asset("lib/worker.mjs").contains("persisted"))
    }

    @Test fun manifestDeclaresSeparateOptInAccessibilityServiceAndLoopbackOnlyDesign() {
        val manifest = projectFile("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\".control.ControlAccessibilityService\""))
        assertTrue(manifest.contains("android:name=\".control.DeviceControlService\""))
        assertTrue(manifest.contains("@xml/control_accessibility_config"))
        assertTrue(manifest.contains("android:name=\".control.ControlApprovalActivity\""))
        assertFalse(ControlPrefs::class.java.declaredMethods.any { it.name.startsWith("set") && it.name.contains("Token") })
    }

    @Test fun manifestDeclaresOfficialShizukuSuiProviderForBinderAndPermissionCallbacks() {
        val manifest = projectFile("src/main/AndroidManifest.xml").readText()
        // Provider name is inside its opening tag; locate the nearest preceding <provider and extract the element.
        val open = manifest.lastIndexOf("<provider", manifest.indexOf("rikka.shizuku.ShizukuProvider"))
        assertTrue("ShizukuProvider missing", open >= 0)
        val block = manifest.substring(open).substringBefore("/>")
        assertTrue(block.contains("android:name=\"rikka.shizuku.ShizukuProvider\""))
        assertTrue(block.contains("android:authorities=\"\${applicationId}.shizuku\""))
        assertTrue(block.contains("android:multiprocess=\"false\""))
        assertTrue(block.contains("android:enabled=\"true\""))
        assertTrue(block.contains("android:exported=\"true\""))
        assertTrue(block.contains("android:permission=\"android.permission.INTERACT_ACROSS_USERS_FULL\""))
        val main = projectFile("src/main/java/com/dsh/launcher/control/ShizukuGateway.kt").readText()
        assertFalse(main.contains("disableAutomaticSuiInitialization"))
    }
}
