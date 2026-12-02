plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "cn.yuxiaoqiu.fastime"
    compileSdk = 36

    defaultConfig {
        applicationId = "cn.yuxiaoqiu.fastime"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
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
    }
}

// Build libfastime.so (with 16 KB ELF LOAD alignment check) before merging JNI libs.
for (profile in listOf("Debug", "Release")) {
    val buildRust = tasks.register<Exec>("buildFastImeRust$profile") {
        group = "rust"
        description = "Build libfastime.so ($profile) for arm64-v8a"
        workingDir = rootProject.projectDir.resolve("..")
        commandLine(
            listOf("node", "scripts/build-android.mjs") +
                if (profile == "Release") listOf("--release") else emptyList(),
        )
    }
    tasks.matching { it.name.startsWith("merge") && it.name.endsWith("${profile}JniLibFolders") }
        .configureEach { dependsOn(buildRust) }
}

dependencies {
    implementation(project(":yuerchu-ui-compose"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.autofill:autofill:1.1.0")
    implementation("androidx.emoji2:emoji2-emojipicker:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation("junit:junit:4.13.2")
}
