import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        localPropertiesFile.inputStream().use(::load)
    }
}
val vpnSubscriptionUrl = providers.gradleProperty("vpnSubscriptionUrl")
    .orElse(providers.environmentVariable("VPN_SUBSCRIPTION_URL"))
    .orElse(
        localProperties.getProperty("vpnSubscriptionUrl")
            ?: "https://raw.githubusercontent.com/matin-poyani/VPNBACKEND/refs/heads/main/my-sub.txt"
    )
    .get()
val vpnVerifiedSubscriptionUrl = providers.gradleProperty("vpnVerifiedSubscriptionUrl")
    .orElse(providers.environmentVariable("VPN_VERIFIED_SUBSCRIPTION_URL"))
    .orElse(
        localProperties.getProperty("vpnVerifiedSubscriptionUrl")
            ?: "https://raw.githubusercontent.com/matin-poyani/VPNBACKEND/refs/heads/main/valid-servers.txt"
    )
    .get()
val vpnReportApiUrl = providers.gradleProperty("vpnReportApiUrl")
    .orElse(providers.environmentVariable("VPN_REPORT_API_URL"))
    .orElse(localProperties.getProperty("vpnReportApiUrl") ?: "")
    .get()
// This public API origin is safe to include in the APK; GitHub credentials stay on the backend.
val releaseStoreFile = providers.gradleProperty("matinVpnReleaseStoreFile")
    .orElse(providers.environmentVariable("MATIN_VPN_RELEASE_STORE_FILE"))
    .orElse(localProperties.getProperty("matinVpnReleaseStoreFile") ?: "")
    .get()
val releaseStorePassword = providers.gradleProperty("matinVpnReleaseStorePassword")
    .orElse(providers.environmentVariable("MATIN_VPN_RELEASE_STORE_PASSWORD"))
    .orElse(localProperties.getProperty("matinVpnReleaseStorePassword") ?: "")
    .get()
val releaseKeyAlias = providers.gradleProperty("matinVpnReleaseKeyAlias")
    .orElse(providers.environmentVariable("MATIN_VPN_RELEASE_KEY_ALIAS"))
    .orElse(localProperties.getProperty("matinVpnReleaseKeyAlias") ?: "")
    .get()
val releaseKeyPassword = providers.gradleProperty("matinVpnReleaseKeyPassword")
    .orElse(providers.environmentVariable("MATIN_VPN_RELEASE_KEY_PASSWORD"))
    .orElse(localProperties.getProperty("matinVpnReleaseKeyPassword") ?: "")
    .get()
val hasReleaseSigning = listOf(
    releaseStoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword
).all { it.isNotBlank() }
val isAppBundleRequested = gradle.startParameter.taskNames.any {
    it.substringAfterLast(':').startsWith("bundle", ignoreCase = true)
}
val escapedSubscriptionUrl = vpnSubscriptionUrl
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")
val escapedVerifiedSubscriptionUrl = vpnVerifiedSubscriptionUrl
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")
val escapedReportApiUrl = vpnReportApiUrl
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")

android {
    namespace = "com.example.matinvpn"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.matinvpn"
        minSdk = 24
        //noinspection OldTargetApi
        targetSdk = 37
        versionCode = 2
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "VPN_SUBSCRIPTION_URL", "\"$escapedSubscriptionUrl\"")
        buildConfigField(
            "String",
            "VPN_VERIFIED_SUBSCRIPTION_URL",
            "\"$escapedVerifiedSubscriptionUrl\""
        )
        buildConfigField("String", "VPN_REPORT_API_URL", "\"$escapedReportApiUrl\"")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("matinRelease") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("matinRelease")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    splits {
        abi {
            isEnable = !isAppBundleRequested
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    dependencies {
        // کتابخانه‌های AAR محلی VPN و پل TUN
        implementation(files("Libs/libv2ray.aar"))
        implementation(files("Libs/hev-socks5-tunnel-2.21.0.aar"))
        implementation(libs.gson)

        // ... بقیه کدهای قبلی
    }

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}