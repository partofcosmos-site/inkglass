import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localSecrets = Properties().apply {
    val f = rootProject.file("local.secrets.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun secretProp(name: String): String =
    localSecrets.getProperty(name, "").replace("\"", "").trim()

android {
    namespace = "com.dualplane.inkglass"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.dualplane.inkglass"
        minSdk = 31
        targetSdk = 36
        versionCode = 67
        versionName = "14.11.0"
    }

    buildFeatures {
        buildConfig = true
    }

    flavorDimensions += "edition"
    productFlavors {
        create("publicEdition") {
            dimension = "edition"
            buildConfigField("boolean", "IS_PERSONAL_BUILD", "false")
            buildConfigField("String", "PERSONAL_KEYS_OBF", "\"\"")
            buildConfigField("String", "PERSONAL_WORKER_URL", "\"\"")
            buildConfigField("String", "PERSONAL_GATEWAY_URL", "\"\"")
            buildConfigField("String", "PERSONAL_GATEWAY_TOKEN_OBF", "\"\"")
            buildConfigField("String", "ALLOWED_MODELS", "\"\"")
            buildConfigField("String", "PERSONAL_BEAM_RELAYS", "\"\"")
        }
        create("personal") {
            dimension = "edition"
            buildConfigField("boolean", "IS_PERSONAL_BUILD", "true")
            buildConfigField("String", "PERSONAL_KEYS_OBF", "\"${secretProp("PERSONAL_KEYS_OBF")}\"")
            buildConfigField("String", "PERSONAL_WORKER_URL", "\"${secretProp("PERSONAL_WORKER_URL")}\"")
            buildConfigField("String", "PERSONAL_GATEWAY_URL", "\"${secretProp("PERSONAL_GATEWAY_URL")}\"")
            buildConfigField("String", "PERSONAL_GATEWAY_TOKEN_OBF", "\"${secretProp("PERSONAL_GATEWAY_TOKEN_OBF")}\"")
            buildConfigField("String", "ALLOWED_MODELS", "\"${secretProp("ALLOWED_MODELS")}\"")
            buildConfigField("String", "PERSONAL_BEAM_RELAYS", "\"${secretProp("PERSONAL_BEAM_RELAYS")}\"")
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KEYSTORE_PATH")?.trim().orEmpty()
            if (ksPath.isNotEmpty() && file(ksPath).exists()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("KEY_ALIAS") ?: ""
                keyPassword = System.getenv("KEY_PASSWORD") ?: ""
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val relCfg = signingConfigs.findByName("release")
            signingConfig = if (relCfg?.storeFile?.exists() == true) relCfg else signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            val home = System.getProperty("user.home")
            val ts = file("$home/cacerts.jks")
            if (ts.exists()) {
                it.jvmArgs("-Djavax.net.ssl.trustStore=${ts.absolutePath}", "-Djavax.net.ssl.trustStorePassword=changeit")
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
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/*.kotlin_module")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.input:input-motionprediction:1.0.1")
    implementation("androidx.graphics:graphics-core:1.0.4")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:4.3")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
