plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.dsh.launcher"
    // 仅隔离真机验收使用：-PdshTestSuffix=.controltest 可并存安装，不影响正式包名。
    val dshTestSuffix = (project.findProperty("dshTestSuffix") as? String ?: "").takeIf { Regex("^\\.[a-z0-9]+$").matches(it) } ?: ""
    // compileSdk=35：与现有本地 SDK 环境匹配（android-36 platform 需另行下载）；
    // 代码未使用 API 36 特性，androidx 依赖（appcompat/material/core-ktx）均支持 35。
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.dsh.launcher" + dshTestSuffix
        minSdk = 24
        targetSdk = 28
        // 300 > 历史所有包（曾临时用过 commit 计数到 248）：保证任何情况下可直接覆盖安装
        versionCode = 334
        versionName = "4.34.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // CI 里 workflow 已把 DSH_KEYSTORE_B64 解码为 DSH_KEYSTORE_FILE 指向的
            // release.keystore 文件；文件存在时用正式 release 签名，否则回退 debug
            // 签名（本地可构建）。正式签名是绕过 ColorOS 对 debug 签名 app 的
            // exec 过滤的关键假设验证。
            val ksFile = File(System.getenv("DSH_KEYSTORE_FILE") ?: "release.keystore")
            val ksPass = System.getenv("DSH_KEYSTORE_PASS").orEmpty()
            if (ksFile.isFile && ksPass.isBlank()) {
                throw GradleException("DSH_KEYSTORE_PASS is required when DSH_KEYSTORE_FILE points to a keystore; configure it through environment/GitHub Secrets, never hardcode signing passwords.")
            }
            if (ksFile.isFile) {
                signingConfig = signingConfigs.create("release") {
                    storeFile = ksFile
                    storePassword = ksPass
                    keyAlias = "dsh"
                    keyPassword = ksPass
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
            // Robolectric 会转换部分 JDK 网络类；同 JVM 后续真实 TLS 套接字需反射 InetAddress.holder。
            all { it.jvmArgs("--add-opens=java.base/java.net=ALL-UNNAMED") }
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
    // 仅在本机生成 Magpie 远程 PWA 的私有根 CA、服务器证书与签名校验；私钥不离开应用私有加密存储。
    implementation("org.bouncycastle:bcpkix-jdk18on:1.80.2")
    implementation("org.bouncycastle:bcprov-jdk18on:1.80.2")
    implementation("org.bouncycastle:bcutil-jdk18on:1.80.2")
    // 可选 Shizuku/SUI 后端：仅使用官方 binder API/provider，未授权时所有能力保持不可用。
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // Miuix Android 模块按技能锁定 0.9.5-rc06；Compose 1.13 由官方构件传递。
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-icons-symbol-android:0.9.5-rc06")
    implementation("androidx.activity:activity-compose:1.13.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.test:core:1.6.1")
}
