import java.util.Properties

plugins { id("com.android.application") }

// Release signing key lives outside the repo: ~/.screentranslator/keystore.properties
val ksProps = Properties().apply {
    val f = File(System.getProperty("user.home"), ".screentranslator/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Local test defaults for the LLM provider (never committed): ~/.screentranslator/llm.properties
val llmProps = Properties().apply {
    val f = File(System.getProperty("user.home"), ".screentranslator/llm.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun llm(k: String) = "\"" + llmProps.getProperty(k, "").replace("\"", "") + "\""

android {
    namespace = "com.gaoqi.screentranslator"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.gaoqi.screentranslator.ai"
        minSdk = 26
        targetSdk = 36
        versionCode = 6
        versionName = "1.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += "arm64-v8a" }
        // Release builds carry no LLM endpoint or key: the user enters them in the app's settings.
        buildConfigField("String", "LLM_BASE_URL", "\"\"")
        buildConfigField("String", "LLM_API_KEY", "\"\"")
        buildConfigField("String", "LLM_MODEL", "\"\"")
    }
    signingConfigs {
        if (ksProps.containsKey("storeFile")) create("release") {
            storeFile = File(ksProps.getProperty("storeFile"))
            storePassword = ksProps.getProperty("storePassword")
            keyAlias = ksProps.getProperty("keyAlias")
            keyPassword = ksProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        // Debug builds only: prefill the test endpoint from ~/.screentranslator/llm.properties (never committed).
        getByName("debug") {
            buildConfigField("String", "LLM_BASE_URL", llm("baseUrl"))
            buildConfigField("String", "LLM_API_KEY", llm("apiKey"))
            buildConfigField("String", "LLM_MODEL", llm("model"))
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
            // Hand-test builds only (gradle -PprefillLlm): prefill the test endpoint. Store builds never set it.
            if (project.hasProperty("prefillLlm")) {
                buildConfigField("String", "LLM_BASE_URL", llm("baseUrl"))
                buildConfigField("String", "LLM_API_KEY", llm("apiKey"))
                buildConfigField("String", "LLM_MODEL", llm("model"))
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            System.getProperty("probeIn")?.let { v -> it.systemProperty("probeIn", v) }
            System.getProperty("probeOut")?.let { v -> it.systemProperty("probeOut", v) }
        }
    }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.20.0")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
