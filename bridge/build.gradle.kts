import org.gradle.api.tasks.compile.AbstractCompile
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// PR runners have no signing secrets. Their APKs are signed by a separate,
// trusted workflow after the build; ordinary local/release builds still require
// the release keystore and never fall back to the debug key.
val unsignedBuild = providers.gradleProperty("hyperportal.unsigned")
    .map { it.toBooleanStrict() }.getOrElse(false)

android {
    namespace = "com.github.leaf.hyperportal"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    ndkVersion = "26.1.10909125"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    defaultConfig {
        applicationId = "com.github.leaf.hyperportal"
        minSdk = 34
        targetSdk = 37
        versionCode = 24
        versionName = "0.3.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (!unsignedBuild) create("release") {
            val credentials = rootProject.file(".sign/qianming.txt")
            if (!credentials.isFile) {
                throw GradleException(
                    "Missing .sign/qianming.txt. Put the release keystore and qianming.txt in .sign/ (git-ignored).",
                )
            }
            val lines = credentials.readLines().map { it.trim() }
            fun signingValue(key: String): String {
                val index = lines.indexOf(key)
                if (index < 0 || index + 1 >= lines.size || lines[index + 1].isEmpty()) {
                    throw GradleException("Missing $key in ${credentials.path}")
                }
                return lines[index + 1]
            }
            storeFile = rootProject.file(".sign/my-release-key.jks")
            storePassword = signingValue("KEYSTORE_PASSWORD")
            keyAlias = signingValue("ALIAS")
            keyPassword = signingValue("KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            // Normal development/test builds stay unminified. Pass
            // -Phyperportal.minify=true (python tools/build.py bridge --r8)
            // only for a pre-release R8 verification build. AES is never R8'd.
            isMinifyEnabled = (project.findProperty("hyperportal.minify") as String?)?.toBoolean() ?: false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (unsignedBuild) null else signingConfigs.getByName("release")
        }
        debug {
            signingConfig = if (unsignedBuild) null else signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        compose = true
    }

    sourceSets.named("main") {
        java.srcDir("../shared/src/main/java")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            merges += "META-INF/xposed/*"
        }
    }
}

// Compile the AES-side pure-Java LivePhotoRules into the unit-test classpath only
// (bridge unit tests never link the rest of the AES dex or alter release APKs).
val livePhotoRulesUnitTestClasses = layout.buildDirectory.dir("livePhotoRulesUnitTest/classes")
val compileLivePhotoRulesForUnitTest = tasks.register<JavaCompile>("compileLivePhotoRulesForUnitTest") {
    source(rootProject.file("aes/src/dev/dragshare/catcher/LivePhotoRules.java"))
    classpath = files()
    destinationDirectory.set(livePhotoRulesUnitTestClasses)
    options.encoding = "UTF-8"
    options.release.set(11)
}

afterEvaluate {
    tasks.matching { it.name == "compileDebugUnitTestJavaWithJavac" || it.name == "compileDebugUnitTestKotlin" }.configureEach {
        dependsOn(compileLivePhotoRulesForUnitTest)
        (this as? AbstractCompile)?.let { compileTask ->
            compileTask.classpath = (compileTask.classpath ?: files()) + files(livePhotoRulesUnitTestClasses)
        }
    }
    tasks.named<Test>("testDebugUnitTest") {
        dependsOn(compileLivePhotoRulesForUnitTest)
        testTaskClasspathWithLiveRules()
    }
}

fun Test.testTaskClasspathWithLiveRules() {
    classpath = classpath + files(livePhotoRulesUnitTestClasses)
}

dependencies {
    compileOnly(libs.libxposed.api)

    implementation(libs.libxposed.service)
    implementation(libs.activity.compose)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.miuix.ui.android)
    implementation(libs.miuix.preference.android)
    implementation(libs.miuix.icons.symbol.android)
    implementation(libs.miuix.blur.android)
    implementation(libs.miuix.glass.android)
    implementation(libs.zxing.core)
    implementation(libs.mlkit.text.recognition.japanese)
    implementation(libs.mlkit.text.recognition.korean)

    testImplementation(libs.junit)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}
