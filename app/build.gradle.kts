import java.math.BigDecimal
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    jacoco
}

android {
    namespace = "io.github.lefevre7.bonsaichat"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.lefevre7.bonsaichat"
        minSdk = 31
        targetSdk = 36
        // Bump both at every change (AGENTS.md): versionCode by 1, versionName by semver.
        versionCode = 7
        versionName = "0.4.0"
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // The on-device engine test needs the 2B on the phone and a few minutes: it runs only when asked for,
        // with -Pandroid.testInstrumentationRunnerArguments.engine=true.
        if (providers.gradleProperty("android.testInstrumentationRunnerArguments.engine").orNull != "true") {
            testInstrumentationRunnerArguments["notAnnotation"] = "io.github.lefevre7.bonsaichat.OnDeviceEngine"
        }
        manifestPlaceholders["appLabel"] = "Bonsai Chat"
    }

    buildTypes {
        debug {
            // A separate app (io.github.lefevre7.bonsaichat.debug): instrumented tests install and then
            // uninstall the app they test, and must never touch the real app's chats and models.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            manifestPlaceholders["appLabel"] = "Bonsai Chat (debug)"
            enableUnitTestCoverage = true
            enableAndroidTestCoverage = true
        }
        release {
            isMinifyEnabled = false
            // Test builds: signed with the debug key so they install by sideloading.
            signingConfig = signingConfigs.getByName("debug")
        }
        // For GitHub Releases: the release build with no signature, for the owner to sign
        // (owner's choice, 2026-12-29). assembleUnsignedRelease makes
        // build/outputs/apk/unsignedRelease/app-unsignedRelease-unsigned.apk.
        create("unsignedRelease") {
            initWith(getByName("release"))
            signingConfig = null
            matchingFallbacks += "release"
        }
    }

    lint {
        // Lint runs at every change (AGENTS.md, owner's answer 14A) and warnings fail it too.
        // The decided exceptions, each with its reason, are in lint.xml.
        abortOnError = true
        warningsAsErrors = true
        lintConfig = file("lint.xml")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testCoverage {
        jacocoVersion = "0.8.13"
    }

    testOptions {
        unitTests {
            // Robolectric reads the app's manifest and resources.
            isIncludeAndroidResources = true
            all { test ->
                // Opt-in live tests (real network): ./gradlew testDebugUnitTest -Pbonsai.live=true
                test.systemProperty("bonsai.live", providers.gradleProperty("bonsai.live").getOrElse("false"))
                test.maxHeapSize = "2g"
            }
        }
    }

    packaging {
        // llama.cpp loads its CPU versions (libggml-cpu-*.so) by scanning the app's native
        // library folder, so the libraries must be extracted to disk.
        jniLibs.useLegacyPackaging = true
    }
}

dependencies {
    // Only libraries already in this Mac's Gradle cache (the owner's other apps use them): the build works offline.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation(platform("androidx.compose:compose-bom:2026.05.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    // JVM tests (src/test): JUnit 4, MockK, coroutine tests, Robolectric (real org.json, SQLite and graphics),
    // Compose UI under Robolectric, MockWebServer.
    testImplementation("junit:junit:4.13.2")
    testImplementation("io.mockk:mockk-jvm:1.14.11")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test-jvm:1.11.0")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.test:core-ktx:1.7.0")
    testImplementation("androidx.test.ext:junit-ktx:1.3.0")
    testImplementation("androidx.compose.ui:ui-test-junit4-android:1.11.1")
    // Compose's test library asks for Espresso 3.5.0, whose jsr305 2.0.2 isn't in the offline cache; 3.7.0 is.
    testImplementation("androidx.test.espresso:espresso-core:3.7.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    // Instrumented tests (src/androidTest): the real app on a phone or emulator.
    androidTestImplementation("androidx.test:core-ktx:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.ext:junit-ktx:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4-android:1.11.1")

    // The empty activity Compose tests draw screens in (debug builds only).
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// ----------------------------------------------------------------------------------- coverage
// Line and branch coverage with JaCoCo, like StockSignal. Two reports:
//  - jvmCoverageReport / jvmCoverageVerification: the JVM tests only (no phone needed);
//  - mergedDebugCoverageReport / mergedDebugCoverageVerification: JVM tests plus the instrumented
//    tests on a connected phone or emulator.
// The minimums are a ratchet: the coverage measured when they were set (AGENTS.md). Raise them as
// coverage grows; never lower them to make a change pass.

jacoco {
    toolVersion = "0.8.13"
}

// Something in the build asks for JaCoCo 0.8.14, which isn't in the offline cache (0.8.13, .15 and .16 are):
// hold every JaCoCo artifact at 0.8.13.
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jacoco") useVersion("0.8.13")
    }
}

tasks.withType<Test>().configureEach {
    extensions.configure(JacocoTaskExtension::class.java) {
        // Robolectric loads app classes in its own class loader.
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}

val coverageExcludes = listOf(
    "**/R.class",
    "**/R$*.class",
    "**/BuildConfig.*",
    "**/Manifest*.*",
    // Kotlin and Compose compiler output that isn't code written for the app.
    "**/ComposableSingletons${'$'}*.class",
    "**/*${'$'}WhenMappings.class",
    "**/*${'$'}DefaultImpls.class",
)

fun coverageClasses() = files(
    fileTree(layout.buildDirectory.dir("intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes")) {
        exclude(coverageExcludes)
    },
)

fun jvmCoverageData() = fileTree(layout.buildDirectory) {
    include("outputs/unit_test_code_coverage/debugUnitTest/*.exec")
}

fun mergedCoverageData() = fileTree(layout.buildDirectory) {
    include(
        "outputs/unit_test_code_coverage/debugUnitTest/*.exec",
        "outputs/code_coverage/debugAndroidTest/connected/**/*.ec",
    )
}

fun JacocoReport.configureReport(data: () -> FileTree) {
    group = "verification"
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(true)
    }
    sourceDirectories.setFrom(files("src/main/kotlin"))
    classDirectories.setFrom(coverageClasses())
    executionData.setFrom(data())
}

fun JacocoCoverageVerification.minimums(data: () -> FileTree, line: String, branch: String) {
    group = "verification"
    sourceDirectories.setFrom(files("src/main/kotlin"))
    classDirectories.setFrom(coverageClasses())
    executionData.setFrom(data())
    violationRules {
        rule {
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = BigDecimal(line)
            }
            limit {
                counter = "BRANCH"
                value = "COVEREDRATIO"
                minimum = BigDecimal(branch)
            }
        }
    }
}

val jvmCoverageReport = tasks.register<JacocoReport>("jvmCoverageReport") {
    description = "JaCoCo report for the JVM tests (build/reports/jacoco/jvmCoverageReport/html)."
    dependsOn("testDebugUnitTest")
    configureReport(::jvmCoverageData)
}

tasks.register<JacocoCoverageVerification>("jvmCoverageVerification") {
    description = "Fails if the JVM tests' line or branch coverage drops below the ratchet."
    dependsOn(jvmCoverageReport)
    // Measured 2026-12-29: 0.1.1 had 88.9% of lines (1,351 of 1,519) and 66.3% of branches (860 of 1,298);
    // 0.2.0 has 89.4% (1,419 of 1,587) and 66.5% (889 of 1,336); 0.3.0 has 90.3% (1,625 of 1,799) and 71.6% (1,129 of 1,577);
    // 0.3.1 has 91.4% (1,848 of 2,023) and 73.7% (1,208 of 1,639); 0.4.0 has 92.3% (1,929 of 2,091) and 76.1% (1,337 of 1,758).
    minimums(::jvmCoverageData, line = "0.92", branch = "0.76")
}

val mergedDebugCoverageReport = tasks.register<JacocoReport>("mergedDebugCoverageReport") {
    description = "JaCoCo report for the JVM and instrumented tests together (needs a phone or emulator)."
    dependsOn("testDebugUnitTest", "connectedDebugAndroidTest")
    configureReport(::mergedCoverageData)
}

tasks.register<JacocoCoverageVerification>("mergedDebugCoverageVerification") {
    description = "Fails if the merged line or branch coverage drops below the ratchet."
    dependsOn(mergedDebugCoverageReport)
    // Measured 2026-12-29 (0.1.1), without the opt-in engine test: 89.4% of lines (1,358 of 1,519),
    // 67.0% of branches (870 of 1,298); with it: 91.9% and 67.6%. 0.2.0: 89.9% (1,426 of 1,587), 67.4% (900 of 1,336).
    // 0.3.0: 90.8% (1,633 of 1,799), 72.4% (1,141 of 1,577). 0.3.1: 91.7% (1,856 of 2,023), 74.4% (1,220 of 1,639).
    // 0.4.0: 92.6% (1,937 of 2,091), 76.7% (1,349 of 1,758).
    minimums(::mergedCoverageData, line = "0.92", branch = "0.76")
}
