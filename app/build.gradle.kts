plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.dujiao.monitor"; compileSdk = 35
    defaultConfig { applicationId = "com.dujiao.monitor"; minSdk = 26; targetSdk = 35; versionCode = 20; versionName = "1.2.16" }
    signingConfigs {
        create("release") {
            storeFile = file(System.getenv("DUJIAO_KEYSTORE_PATH") ?: "missing-release-keystore.jks")
            storePassword = System.getenv("DUJIAO_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("DUJIAO_KEY_ALIAS") ?: "dujiao-monitor"
            keyPassword = System.getenv("DUJIAO_KEY_PASSWORD")
        }
    }
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    testImplementation("junit:junit:4.13.2")
}
