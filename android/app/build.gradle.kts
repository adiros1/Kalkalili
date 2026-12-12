plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI passes the run number so every build installs as an update over the previous one
val vc = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "com.adir.kalkalili"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.adir.kalkalili"
        minSdk = 26
        targetSdk = 34
        versionCode = vc
        versionName = "1.$vc"
    }

    // Signing key: the encrypted keystore is in the repo, its password is ONLY in the GitHub secret KALK_KS_PASS
    val ksPass = System.getenv("KALK_KS_PASS") ?: ""
    signingConfigs {
        create("fixed") {
            storeFile = file("kalkalili-v2.p12")
            storeType = "PKCS12"
            storePassword = ksPass
            keyAlias = "kalkalili"
            keyPassword = ksPass
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
        getByName("debug") { signingConfig = signingConfigs.getByName("fixed") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    // play-services pulls an old Fragment; ActivityResult APIs need 1.3+
    implementation("androidx.fragment:fragment-ktx:1.8.2")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
}
