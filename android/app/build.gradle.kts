import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.latiao.reader"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.latiao.reader"
        minSdk = 26
        targetSdk = 35
        versionCode = 29
        versionName = "3.0.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            // 签名口令不入库：从环境变量或 android/local.properties 读取。
            // 仓库已公开，切勿把口令写回脚本；keystore 文件本身也不在仓库内。
            val localProps = Properties().apply {
                val local = rootProject.file("local.properties")
                if (local.exists()) load(local.inputStream())
            }
            storeFile = file("../keystore/reader.jks")
            storePassword = System.getenv("READER_STORE_PASSWORD")
                ?: localProps.getProperty("reader.storePassword")
                ?: error("签名口令未配置：请在 android/local.properties 设置 reader.storePassword，或设置环境变量 READER_STORE_PASSWORD")
            keyAlias = "reader"
            keyPassword = System.getenv("READER_KEY_PASSWORD")
                ?: localProps.getProperty("reader.keyPassword")
                ?: error("签名口令未配置：请在 android/local.properties 设置 reader.keyPassword，或设置环境变量 READER_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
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

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi"
        )
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/DEPENDENCIES"
        )
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.5")

    // Room
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // DataStore
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // EPUB/XML 解析统一使用 kxml2：与桌面端 / 验证脚本行为完全一致，
    // 规避部分机型 android.util.Xml(ExpatPullParser) 对 XHTML 自闭合标签与属性的处理差异。
    implementation("net.sf.kxml:kxml2:2.3.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
