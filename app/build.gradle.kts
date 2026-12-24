plugins {
    // AGP 9 has built-in Kotlin support, so the standalone
    // org.jetbrains.kotlin.android plugin is gone — AGP refuses to apply it.
    // The Compose compiler plugin is still applied separately.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.protobuf)
}

android {
    namespace = "org.soulstone.overwatch"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.soulstone.overwatch"
        minSdk = 26
        targetSdk = 35
        versionCode = 43
        versionName = "0.7.1"
    }

    // For debug builds only: a fixed key, so that one made here installs over one
    // made there. It is in the repository, so it proves nothing about who built an
    // APK. Releases were signed with it through v0.6.3, which let anyone make an
    // "update" that installed over the real app. They are now built unsigned, and
    // signed by scripts/sign-release.sh with a key that is not in the repository.
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            // No signingConfig: see above.
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // A release APK otherwise carries a list of its libraries, encrypted so that
    // only Google can read it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(17)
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
}

// Generates WazeProto from src/main/proto/waze.proto. `lite` keeps the runtime and
// the generated code small enough for an app that only speaks one protocol.
protobuf {
    protoc { artifact = libs.protobuf.protoc.get().toString() }
    generateProtoTasks {
        all().forEach { task ->
            // Android projects get no default `java` builtin from the plugin, so
            // create it (maybeCreate keeps this correct either way) and ask for the
            // lite generator to match the protobuf-javalite runtime.
            task.builtins {
                maybeCreate("java").option("lite")
            }
        }
    }
}

dependencies {
    // Play services drags in androidx.fragment 1.1.0, whose FragmentActivity
    // predates the ActivityResult APIs: it failed to call
    // super.onRequestPermissionsResult() and used invalid request codes. Lint
    // fails the release build over it (InvalidFragmentVersionForActivityResult)
    // because MainActivity registers the permission prompt that way. Nothing in
    // this app uses Fragments, so this is a constraint rather than a dependency —
    // it raises a version already on the classpath instead of adding an edge.
    constraints {
        implementation(libs.androidx.fragment) {
            because("play-services pulls fragment 1.1.0, which is unsafe with registerForActivityResult")
        }
    }

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.play.services.location)
    implementation(libs.osmdroid.android)
    implementation(libs.protobuf.javalite)

    debugImplementation(libs.androidx.compose.ui.tooling)
}
