plugins {
    id("com.android.application")
}

android {
    namespace = "com.dsh.nextapp1"
    // compileSdk=35：与现有本地 SDK 环境匹配（android-36 platform 需另行下载）；
    // 代码未使用 API 36 特性，androidx 依赖（appcompat/material/core-ktx）均支持 35。
    compileSdk = 35

    defaultConfig {
        applicationId = "com.dsh.nextapp1"
        minSdk = 24
        targetSdk = 28
        // 300 > 历史所有包（曾临时用过 commit 计数到 248）：保证任何情况下可直接覆盖安装
        versionCode = 300
        versionName = "4.10.2-fix6"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // CI 里 workflow 已把 DSH_KEYSTORE_B64 解码为 DSH_KEYSTORE_FILE 指向的
            // release.keystore 文件；文件存在时用正式 release 签名，否则回退 debug
            // 签名（本地可构建）。正式签名是绕过 ColorOS 对 debug 签名 app 的
            // exec 过滤的关键假设验证。
            val ksFile = File(System.getenv("DSH_KEYSTORE_FILE") ?: "release.keystore")
            if (ksFile.isFile) {
                signingConfig = signingConfigs.create("release") {
                    storeFile = ksFile
                    storePassword = System.getenv("DSH_KEYSTORE_PASS") ?: "[REDACTED_SIGNING_CREDENTIAL]"
                    keyAlias = "dsh"
                    keyPassword = System.getenv("DSH_KEYSTORE_PASS") ?: "[REDACTED_SIGNING_CREDENTIAL]"
                }
            } else {
                signingConfig = signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 内置终端需要原生 libtermux.so
    packaging {
        jniLibs.useLegacyPackaging = false
        // ★ 排除 AGP 的 baseline-profile dexopt 资产（真机事故根因，见 docs §7.11）
        //
        //   release 构建时 AGP 会把 assets/dexopt/baseline.prof(.m) 写进包里，
        //   且**插在 assets 列表最前**——而 AssetManager 对 assets 做字典序二分查找，
        //   该逆序（dexopt > codex-pets）使部分资产查不到：
        //     FileNotFoundException("prebuilt.tgz") / ("termux-bootstrap.zip")
        //   → Termux 无法解压 → 一切依赖 bash 的安装步骤全废（真机 13:27 日志）。
        //   debug 构建不生成 dexopt 资产，故 debug 包从未复现此错。
        //
        //   本模块并未使用 baseline profile 功能（无 baseline-prof*.txt、无
        //   profileinstaller 显式依赖），该资产是 AGP 9 release 构建的附带产物，
        //   排除后无副作用；顺带少 2 个条目。
        assets.excludes += "assets/dexopt/**"
    }

    // targetSdk=28 用于对齐 termux 的 SELinux 域(untrusted_app_27)实验，
    // 低于 Play 商店的 targetSdk 要求，需放行该 lint 检查
    lint {
        disable += "ExpiredTargetSdkVersion"
    }

    // P2-2 测试地基：JVM 单测允许 android.* 桩默认值（Log 等返回 0/null 不抛错）
    testOptions {
        unitTests {
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(project(":terminal-view"))
    implementation("org.apache.commons:commons-compress:1.26.2")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.test:core:1.6.1")
}
