import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// —— 发版流水线配套(2026-12-29, feat/auto-release-workflow):版本号动态推导 ——
// versionName 跟 tag 走:CI 从 push 的 v* tag 注入 RELEASE_TAG;本地回退最近 tag;无 tag 回退 0.1.0。
// versionCode = git 提交总数(单调递增,本地/CI 同 HEAD 同值,不再手工维护)。
private fun git(vararg args: String): String = runCatching {
    ProcessBuilder("git", *args)
        .redirectErrorStream(true)
        .start()
        .inputStream.bufferedReader().readText().trim()
}.getOrDefault("")

val gitCommitCount: Int = git("rev-list", "--count", "HEAD").toIntOrNull() ?: 1
val releaseVersionName: String =
    System.getenv("RELEASE_TAG")?.removePrefix("v")?.ifEmpty { null }
        ?: git("describe", "--tags", "--abbrev=0").removePrefix("v").ifEmpty { null }
        ?: "0.1.0"

// —— Subsonic 内置配置注入(设计 §八/§十一 R5):local.properties 真值 → 构建期生成 Kotlin 源 ——
// 生成至 build/generated/subsonic/(严禁落 src/,T2 验收含 git status 实证);
// 缺键生成 fail-fast 占位:在线域运行时显式失败,本地域功能不受影响;
// CI 从 GitHub Secrets 注入(不入库,repo 为 public,账密严禁明文)。
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
// 配置来源优先级:环境变量(CI GitHub Secrets 注入,2026-12-30 接通) > local.properties(本机开发) > 空占位(fail-fast)
val subsonicUrlProp = System.getenv("SUBSONIC_URL")?.takeIf { it.isNotBlank() } ?: localProps.getProperty("SUBSONIC_URL") ?: ""
val subsonicUserProp = System.getenv("SUBSONIC_USER")?.takeIf { it.isNotBlank() } ?: localProps.getProperty("SUBSONIC_USER") ?: ""
val subsonicPasswordProp = System.getenv("SUBSONIC_PASSWORD")?.takeIf { it.isNotBlank() } ?: localProps.getProperty("SUBSONIC_PASSWORD") ?: ""

/** 生成 SubsonicDefaults.kt(AGP 9 Variant API 范式:DirectoryProperty 输出 + addGeneratedSourceDirectory 接线)。 */
abstract class GenerateSubsonicDefaultsTask : DefaultTask() {
    @get:Input abstract val configUrl: Property<String>
    @get:Input abstract val configUser: Property<String>
    @get:Input abstract val configPassword: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        fun esc(s: String): String =
            s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
                .replace("\r", "\\r").replace("\n", "\\n")
        val pkgDir = outputDir.asFile.get().resolve("com/mplayer/local/data/subsonic")
        pkgDir.mkdirs()
        val src = buildString {
            appendLine("package com.mplayer.local.data.subsonic")
            appendLine()
            appendLine("/**")
            appendLine(" * 内置配置常量(构建期生成,勿手写勿提交——gradle generateSubsonicDefaults 产出至 build/generated/subsonic/)。")
            appendLine(" * 真值来源:本机 local.properties 的 SUBSONIC_URL/SUBSONIC_USER/SUBSONIC_PASSWORD,CI 走 GitHub Secrets。")
            appendLine(" * 缺键生成 fail-fast 占位:isConfigured=false,requireConfig() 运行时显式失败(设计 §十一 R5)。")
            appendLine(" */")
            appendLine("object SubsonicDefaults {")
            appendLine("    const val BASE_URL = \"${esc(configUrl.get())}\"")
            appendLine("    const val USER = \"${esc(configUser.get())}\"")
            appendLine("    const val PASSWORD = \"${esc(configPassword.get())}\"")
            appendLine("    const val CLIENT = \"M_PLAYER\"")
            appendLine("    const val API_VERSION = \"1.16.1\"")
            appendLine()
            appendLine("    val isConfigured: Boolean")
            appendLine("        get() = BASE_URL.isNotBlank() && USER.isNotBlank() && PASSWORD.isNotBlank()")
            appendLine()
            appendLine("    /** 在线域唯一入口:未注入即 fail-fast(本地域功能不受影响)。 */")
            appendLine("    fun requireConfig(): Triple<String, String, String> {")
            appendLine("        check(isConfigured) { \"Subsonic 配置未注入: 本机配 local.properties 的 SUBSONIC_* 或 CI 配 GitHub Secrets\" }")
            appendLine("        return Triple(BASE_URL, USER, PASSWORD)")
            appendLine("    }")
            appendLine("}")
        }
        pkgDir.resolve("SubsonicDefaults.kt").writeText(src)
    }
}

val generateSubsonicDefaults = tasks.register<GenerateSubsonicDefaultsTask>("generateSubsonicDefaults") {
    configUrl.set(subsonicUrlProp)
    configUser.set(subsonicUserProp)
    configPassword.set(subsonicPasswordProp)
    outputDir.set(layout.buildDirectory.dir("generated/subsonic"))
}

androidComponents {
    onVariants { variant ->
        // 生成目录挂进 java 源集:Gradle 携带隐式任务依赖(Kotlin 编译前必先生成);
        // KGP 会把 android java srcDirs 并入 Kotlin 源集(项目源码即走 java/ 目录,同理生效)。
        variant.sources.java?.addGeneratedSourceDirectory(generateSubsonicDefaults) { it.outputDir }
    }
}

android {
    namespace = "com.mplayer.local"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mplayer.local"
        minSdk = 26
        targetSdk = 36
        // 版本号动态推导,规则见文件顶部注释(2026-12-29 发版流水线)
        versionCode = gitCommitCount
        versionName = releaseVersionName
    }

    buildTypes {
        debug {
        }
        release {
            // 评审修复(建议 14):release 签名配置 —— 密码/keystore 路径从 local.properties
            // 读(不入 git);任一项缺失则跳过签名(装机调试用 debug 签名兜底,不阻塞构建)。
            // 混淆暂不开(minify=false):收益需逐条 keep 规则验证,风险大于收益,另行专项。
            val localProps = Properties().apply {
                val f = rootProject.file("local.properties")
                if (f.exists()) f.inputStream().use { load(it) }
            }
            val ksFile = localProps.getProperty("mplayer.release.keystore") ?: ""
            val ksPass = localProps.getProperty("mplayer.release.keystore.password") ?: ""
            val ksAlias = localProps.getProperty("mplayer.release.keystore.alias") ?: ""
            if (ksFile.isNotEmpty() && ksPass.isNotEmpty() && ksAlias.isNotEmpty()) {
                signingConfig = signingConfigs.create("release") {
                    storeFile = rootProject.file(ksFile)
                    storePassword = ksPass
                    keyAlias = ksAlias
                    keyPassword = ksPass
                }
            }
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = true
    }

    testOptions {
        // Robolectric 读 merged assets(Room 迁移测试的 schema JSON 位于 src/test/assets)
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.room.testing)
}

ksp {
    // Room schema 导出(评审 minor 1:M2+ 迁移基线),JSON 入 git
    arg("room.schemaLocation", "$projectDir/schemas")
}
