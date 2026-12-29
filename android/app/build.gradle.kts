import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystore = file("signing.jks")   // git-ignored; scripts/build.sh creates one
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signProp(envKey: String, propKey: String, fallback: String): String =
    System.getenv(envKey)?.takeIf { it.isNotEmpty() }
        ?: localProps.getProperty(propKey)?.takeIf { it.isNotEmpty() }
        ?: (findProperty(propKey) as? String)?.takeIf { it.isNotEmpty() }
        ?: fallback

// Optional FCM wake (kid flavor): app/google-services.json from the Firebase console (client dev.kidguard), git-ignored.
// Its values become the resources the Firebase SDK auto-initialises from, as in parent/. Missing = no push wake (relay polling only).
val fcm: Map<String, String> = file("google-services.json").takeIf { it.exists() }?.let { f ->
    @Suppress("UNCHECKED_CAST")
    val j = groovy.json.JsonSlurper().parse(f) as Map<String, Any?>
    val info = j["project_info"] as Map<String, Any?>
    val client = (j["client"] as List<Map<String, Any?>>).firstOrNull {
        ((it["client_info"] as Map<String, Any?>)["android_client_info"] as Map<String, Any?>)["package_name"] == "dev.kidguard"
    } ?: return@let null
    mapOf(
        "google_app_id" to (client["client_info"] as Map<String, Any?>)["mobilesdk_app_id"] as String,
        "google_api_key" to ((client["api_key"] as List<Map<String, Any?>>).first()["current_key"] as String),
        "project_id" to info["project_id"] as String,
        "gcm_defaultSenderId" to info["project_number"] as String,
    )
} ?: emptyMap()

android {
    namespace = "dev.kidguard"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.kidguard"
        minSdk = 26
        targetSdk = 34
        versionCode = (property("kg.code") as String).toInt()
        versionName = property("kg.version") as String
    }
    // kid = KidGuard (Device Owner child app, kidguard.apk). home = "KidGuard Home" (kidguard-home.apk): the kid launcher
    // alone, its own package, no admin / accessibility / relay / location (src/home/AndroidManifest.xml removes them);
    // code checks BuildConfig.HOME (Flavor.kt) to hide what needs a parent
    flavorDimensions += "app"
    productFlavors {
        create("kid") {
            dimension = "app"; buildConfigField("boolean", "HOME", "false")
            fcm.forEach { (k, v) -> resValue("string", k, v) }
            buildConfigField("String", "FCM_APP_ID", "\"" + (fcm["google_app_id"] ?: "") + "\"")
        }
        create("home") { dimension = "app"; applicationIdSuffix = ".home"; buildConfigField("boolean", "HOME", "true"); buildConfigField("String", "FCM_APP_ID", "\"\"") }
    }
    signingConfigs {
        create("release") {
            storeFile = keystore
            storePassword = signProp("KG_STORE_PASSWORD", "kg.storePassword", "kidguard")
            keyAlias = signProp("KG_KEY_ALIAS", "kg.keyAlias", "kidguard")
            keyPassword = signProp("KG_KEY_PASSWORD", "kg.keyPassword", "kidguard")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystore.exists()) signingConfig = signingConfigs.getByName("release")
            // self-setup ships a native lib (conscrypt, spake2). x86_64 too (+2.5 MB): without it Waydroid / Android-x86 /
            // x86 tablets refuse the whole APK as "app not compatible" (user, 2026-11-20, LineageOS 13 vanilla)
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        }
        debug {
            if (keystore.exists()) signingConfig = signingConfigs.getByName("release")
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        }
    }
    // one UI for the APK (LAN) and the worker (away): ui/index.html + ui/assets/
    sourceSets["main"].assets.srcDirs("../../ui")
    sourceSets["main"].java.srcDir("../shared")   // Digest.kt: one evening-summary builder for the child app (Telegram) and the parent app (notification)
    sourceSets["test"].java.srcDir("../shared-test")   // UiPackTest: the same JVM test runs in both apps
    // the apps serve only index.html + assets/; the installer pages + their bundle are for the worker / a browser
    androidResources {
        ignoreAssetsPatterns += listOf("!install.html", "!qr.html", "!provision.json", "!vendor")
        // UI languages: English (res/values, default) + Vietnamese (res/values-vi). Also drops libraries' other languages.
        // New language: add res/values-<lang>/strings.xml, list it here and in res/xml/locales_config.xml (Android 13+ per-app language).
        localeFilters += listOf("en", "vi")
    }
    // BouncyCastle (via libadb) ships 1.2 MB of Picnic post-quantum tables; adb pairing never uses them
    packaging { resources { excludes += "org/bouncycastle/pqc/**" } }
    buildFeatures { buildConfig = true; resValues = true }
    lint { checkReleaseBuilds = false }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
    kotlinOptions { jvmTarget = "11" }
}

// KidGuard Home has no self-setup (adb over Wi-Fi): drop its native libs (~2.5 MB per ABI); R8 drops the classes
androidComponents {
    onVariants(selector().withFlavor("app" to "home")) { v ->
        v.packaging.jniLibs.excludes.addAll(listOf("**/libconscrypt_jni.so", "**/libspake2.so"))
    }
}

dependencies {
    // self-setup: the phone runs adb against itself over Wireless debugging (SelfSetupActivity)
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("com.github.MuntashirAkon:sun-security-android:1.1")   // X509 cert for the adb TLS key
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    "kidImplementation"("com.google.firebase:firebase-messaging:24.1.0")   // push wake (KidPush, kid flavor only)
    implementation("com.google.zxing:core:3.5.3")   // pairing QR on the child screen
    // writes src/main/baseline-prof.txt's AOT profile at first start: the launcher is compiled at once instead of
    // running interpreted / JIT for its first seconds (~70 ms frames on the first swipes after an install or a kill)
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
