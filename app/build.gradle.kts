import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Signing and versioning come from the environment / -P flags (see .github/workflows/release.yml).
// Nothing secret is stored in the repository.
val keystorePath: String? = System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val appVersionName: String = (findProperty("versionName") as String?) ?: "0.1.0"
val appVersionCode: Int = ((findProperty("versionCode") as String?) ?: "1").toInt()

android {
    namespace = "com.deeper.gamedesk"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.deeper.gamedesk"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        // Instrumentation tests (SessionEndScreenshotTest) run under
        // AndroidJUnitRunner. Without this AGP defaults to the platform
        // JUnit3 runner, which cannot discover @RunWith(AndroidJUnit4) classes
        // ("No tests found in ...").
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val releaseSigning = if (keystorePath != null) {
        signingConfigs.create("release") {
            storeFile = file(keystorePath)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")

            keyPassword = System.getenv("KEY_PASSWORD")
        }
    } else {
        null
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = releaseSigning
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // MigrationTestHelper reads schemas from the app's assets as
    // <dbClass>/<version>.json (no "schemas/" prefix). The committed schemas live
    // in app/schemas/ (the Room export dir), so merge that directory into the
    // DEBUG assets only: unit tests run the debug variant, and the release APK
    // stays clean of test fixtures.
    sourceSets {
        getByName("debug") {
            assets.srcDir("$projectDir/schemas")
        }
    }

    lint {
        // lintDebug runs in CI; skip the extra vital-lint pass during assembleRelease.
        checkReleaseBuilds = false
    }


    testOptions {
        unitTests {
            // Robolectric needs merged resources/manifest to run Room tests on the JVM.
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

ksp {
    // Exported schemas are committed so every future migration can be tested against them.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)

    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.room.testing)

    // Screenshot instrumentation test (SessionEndScreenshotTest): UiAutomator
    // drives the real app on an emulator; runner supplies InstrumentationRegistry.
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.uiautomator)
}


// ---- Robolectric runtime jar, resolved by Gradle instead of by the test JVM ----------------
// Robolectric normally downloads android-all-instrumented itself, at test time, with no retry:
// one dropped connection fails every Robolectric test at once (CI run 49096416620 lost 412 tests
// this way although the code was fine). Gradle resolves the same jar through its cache with
// retries, and Robolectric then runs in offline mode against the resolved copy. The version
// must match the SDK that robolectric 4.14.1 selects for targetSdk 35.
// One configuration per SDK: two versions of the same module in a single configuration would be
// conflict-resolved down to one jar. SDK 35 is the default (from targetSdk); SupplierScreensTest
// pins @Config(sdk = [33]).
val robolectricSdkJars = listOf(
    "org.robolectric:android-all-instrumented:15-robolectric-12650502-i7",
    "org.robolectric:android-all-instrumented:13-robolectric-9030017-i7",
).mapIndexed { index, coordinate ->
    configurations.create("robolectricAndroidAll$index") {
        isCanBeConsumed = false
        isCanBeResolved = true
        dependencies.add(coordinate.let { project.dependencies.create(it) })
    }
}

val robolectricDepsDir = layout.buildDirectory.dir("robolectric-deps")

val prepareRobolectricJars by tasks.registering(Copy::class) {
    robolectricSdkJars.forEach { from(it) }
    into(robolectricDepsDir)
}

tasks.withType<Test>().configureEach {
    dependsOn(prepareRobolectricJars)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricDepsDir.get().asFile.absolutePath)
}
