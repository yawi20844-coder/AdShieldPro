plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

val githubUpdateRepository = providers.gradleProperty("githubUpdateRepository")
    .orElse(providers.environmentVariable("GITHUB_UPDATE_REPOSITORY"))
    .orElse("yawi20844-coder/AdShieldPro")
    .get()
val escapedGithubUpdateRepository = githubUpdateRepository.replace("\\", "\\\\").replace("\"", "\\\"")
val releaseKeystorePath = providers.gradleProperty("adshieldKeystorePath")
    .orElse(providers.environmentVariable("ADSHIELD_KEYSTORE_PATH"))
    .orNull
val releaseKeystorePassword = providers.gradleProperty("adshieldKeystorePassword")
    .orElse(providers.environmentVariable("ADSHIELD_KEYSTORE_PASSWORD"))
    .orNull
val releaseKeyAlias = providers.gradleProperty("adshieldKeyAlias")
    .orElse(providers.environmentVariable("ADSHIELD_KEY_ALIAS"))
    .orNull
val releaseKeyPassword = providers.gradleProperty("adshieldKeyPassword")
    .orElse(providers.environmentVariable("ADSHIELD_KEY_PASSWORD"))
    .orNull
// Keep intermediate build artifacts outside OneDrive to prevent Windows OneDrive cloud-filter
// file locking (AccessDeniedException on R.jar during javac), and automatically mirror outputs
// (APKs, AABs, and test reports) into $projectDir/build/outputs.
val externalBuildRoot = System.getenv("LOCALAPPDATA") ?: System.getProperty("java.io.tmpdir")
val externalBuildDir = file("$externalBuildRoot/adshield_pro_build/app")
layout.buildDirectory.set(externalBuildDir)

tasks.matching {
    it.name.startsWith("assemble") || it.name.startsWith("bundle") || it.name.startsWith("test")
}.configureEach {
    doLast {
        val srcOutputs = File(externalBuildDir, "outputs")
        if (srcOutputs.exists()) {
            val dstOutputs = File(projectDir, "build/outputs")
            srcOutputs.copyRecursively(dstOutputs, overwrite = true)
        }
        val srcReports = File(externalBuildDir, "reports")
        if (srcReports.exists()) {
            val dstReports = File(projectDir, "build/reports")
            srcReports.copyRecursively(dstReports, overwrite = true)
        }
    }
}

android {
    namespace = "com.adshield.pro"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.adshield.pro"
        minSdk = 29
        targetSdk = 36
        versionCode = 30200
        versionName = "3.2.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        buildConfigField(
            "String",
            "GITHUB_UPDATE_REPOSITORY",
            "\"$escapedGithubUpdateRepository\""
        )

    }

    signingConfigs {
        create("releaseConfig") {
            val ksPath = releaseKeystorePath
            if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
                storeFile = file(ksPath)
                // Allow either a traditional JKS or an OpenSSL-generated PKCS#12 store.
                // The extension selects the format explicitly instead of relying on JDK defaults.
                storeType = if (ksPath.endsWith(".p12", ignoreCase = true) ||
                    ksPath.endsWith(".pfx", ignoreCase = true)
                ) "PKCS12" else "JKS"
                storePassword = releaseKeystorePassword ?: ""
                keyAlias = releaseKeyAlias ?: ""
                keyPassword = releaseKeyPassword ?: ""
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            val releaseSign = signingConfigs.getByName("releaseConfig")
            // Without signing material AGP labels output app-release-unsigned.apk. Production
            // releases must use the validated Actions keystore; never publish that unsigned APK.
            if (releaseSign.storeFile != null) {
                signingConfig = releaseSign
            }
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
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        val releaseSign = android.signingConfigs.getByName("releaseConfig")
        val fullyConfigured = releaseSign.storeFile?.isFile == true &&
            !releaseSign.storePassword.isNullOrBlank() &&
            !releaseSign.keyAlias.isNullOrBlank() &&
            !releaseSign.keyPassword.isNullOrBlank()
        val nothingConfigured = releaseSign.storeFile == null &&
            releaseSign.storePassword.isNullOrBlank() &&
            releaseSign.keyAlias.isNullOrBlank() &&
            releaseSign.keyPassword.isNullOrBlank()
        // A PARTIAL configuration is always an error: silently producing an unsigned APK
        // when the operator meant to sign it would ship a build whose signature cannot
        // update the previous release.
        require(fullyConfigured || nothingConfigured) {
            "Release signing is only partially configured. Set all of ADSHIELD_KEYSTORE_PATH, " +
                "ADSHIELD_KEYSTORE_PASSWORD, ADSHIELD_KEY_ALIAS, and ADSHIELD_KEY_PASSWORD, or none of them."
        }
        if (!fullyConfigured) {
            logger.lifecycle(
                "WARNING: no signing material present - producing an UNSIGNED release APK " +
                    "(app-release-unsigned.apk). It must be signed before publishing; see " +
                    "docs/BUILD_AND_SIGNING_GUIDE.md."
            )
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

// Room exports the same schema file from every variant. Debug and release KSP tasks can run in
// parallel during lint/build verification, which intermittently produces an "Empty schema file"
// failure when one variant reads the file while the other is writing it. Serialize release KSP
// after debug KSP without disabling Gradle's parallel execution for unrelated tasks.
tasks.matching { it.name.startsWith("kspRelease") }.configureEach {
    mustRunAfter(tasks.matching { it.name.startsWith("kspDebug") })
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.okhttp)
    // Embedded Chromium network stack for DNS-over-HTTP/3 (adds roughly 6 MB per ABI).
    implementation(libs.cronet.embedded)
    implementation(libs.androidx.webkit)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
