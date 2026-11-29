plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.ryomeblog.coderoam"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.ryomeblog.coderoam"
        minSdk = 29
        targetSdk = 36
        // リリース時は release.yml がタグから渡す（vX.Y.Z → X*10000+Y*100+Z）
        versionCode = System.getenv("CODEROAM_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = System.getenv("CODEROAM_VERSION_NAME") ?: "0.1.0-dev"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // 署名鍵は CI の環境変数からのみ受け取る（リポジトリに鍵・パスワードを置かない）
    val ks = System.getenv("CODEROAM_KEYSTORE")
    signingConfigs {
        if (ks != null) {
            create("release") {
                storeFile = file(ks)
                storePassword = System.getenv("CODEROAM_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("CODEROAM_KEY_ALIAS")
                keyPassword = System.getenv("CODEROAM_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            if (ks != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/BCKEY.DSA", "META-INF/BCKEY.SF",
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
            )
        }
    }
}

// VM準備スクリプトを同梱（内容閲覧可能・版固定）
androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addStaticSourceDirectory(rootProject.file("scripts").path)
    }
}

dependencies {
    implementation(project(":core:setup"))
    implementation(project(":core:ssh"))
    implementation(project(":core:storage"))
    implementation(project(":core:terminal"))
    implementation(project(":core:files"))
    implementation(project(":core:git"))
    implementation(project(":core:preview"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.webkit)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.bcprov)
    implementation(libs.bcpkix)
    implementation(libs.slf4j.nop)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    debugImplementation(libs.compose.ui.test.manifest)
}
