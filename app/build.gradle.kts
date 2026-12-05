plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// CI에서 서명 키를 환경 변수로 받는다. 없으면 디버그 키로 서명한다(빌드마다 키가 바뀜).
val keystorePath: String? = System.getenv("SIGNING_KEYSTORE_PATH")
val hasFixedKey = !keystorePath.isNullOrBlank() && file(keystorePath).exists()

android {
    namespace = "io.github.xoxow.reading"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.xoxow.reading"
        minSdk = 26
        targetSdk = 35
        // 빌드 번호가 늘 커져야 기존 앱 위에 업데이트 설치가 된다
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.${versionCode}-m1"
        ndk {
            // 대부분의 최신 폰. 앱 크기를 줄이기 위해 64비트 ARM만 포함한다
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (hasFixedKey) {
            create("fixed") {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (hasFixedKey) {
                signingConfigs.getByName("fixed")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    // MuPDF: PDF 분석·렌더링
    implementation("com.artifex.mupdf:fitz:1.28.5")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    // 안드로이드에 들어 있는 org.json을 JVM 단위 테스트에서도 쓰기 위해
    testImplementation("org.json:json:20240303")
}
