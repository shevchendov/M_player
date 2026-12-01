import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.mplayer.local"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mplayer.local"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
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
