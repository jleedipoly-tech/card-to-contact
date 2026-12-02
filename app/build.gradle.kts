plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI가 빌드 번호를 넣어 줌 (업데이트 설치가 되려면 versionCode가 매번 커져야 함)
val ciVersionCode = System.getenv("VERSION_CODE")?.toIntOrNull()
val ciVersionName = System.getenv("VERSION_NAME")
// 릴리스 서명 키 (GitHub Secrets → CI 환경 변수). 없으면 debug 서명으로 빌드
val signStore = System.getenv("SIGNING_STORE_FILE")

android {
    namespace = "com.lnk.cardscan"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lnk.cardscan"
        minSdk = 28
        targetSdk = 35
        versionCode = ciVersionCode ?: 2
        versionName = ciVersionName ?: "1.1"
    }

    signingConfigs {
        if (signStore != null && file(signStore).exists()) {
            create("release") {
                storeFile = file(signStore)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.google.android.material:material:1.12.0")
    // 기기 내장 한국어 문자 인식 (오프라인, 무료)
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")
    // 명함 읽기 규칙(CardParser) 시험
    testImplementation("junit:junit:4.13.2")
}
