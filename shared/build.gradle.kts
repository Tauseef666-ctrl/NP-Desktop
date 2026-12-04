/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.jetbrains.kotlin.multiplatform)
    alias(libs.plugins.jetbrains.kotlin.compose)
    alias(libs.plugins.jetbrains.compose.multiplatform)
    alias(libs.plugins.koin)
    alias(libs.plugins.jetbrains.kotlinx.serialization)
    alias(libs.plugins.about.libraries)
}

// Better than adding a third-party dependency for something as simple as this
// https://stackoverflow.com/a/74771876/8446131
val buildConfigGenerator by tasks.registering(Sync::class) {
    val buildConfigPackage = NEWPIPE_APPLICATION_ID_NEW
    val rawClass = """
        package $buildConfigPackage

        object BuildConfig {
            const val VERSION_NAME = "$NEWPIPE_VERSION_NAME"
            const val APP_NAME = "NewPipe"
        }
    """.trimIndent()
    from(resources.text.fromString(rawClass)) {
        rename { "BuildConfig.kt" }
        into(buildConfigPackage.replace(".", "/"))
    }
    into(layout.buildDirectory.dir("generated/kotlin/"))
}

// JAVE publishes one ffmpeg binary per platform. Depending on the single binary for the build
// host instead of jave-all-deps keeps every other platform's ffmpeg out of the app image, the
// SBOM and the dependency scan.
val javeNative = run {
    val os = System.getProperty("os.name")
    val arch = System.getProperty("os.arch")
    when {
        os.startsWith("Windows", ignoreCase = true) && arch in setOf("aarch64", "arm64") ->
            libs.jave.nativebin.win.arm64
        os.startsWith("Windows", ignoreCase = true) ->
            libs.jave.nativebin.win64
        os.startsWith("Mac", ignoreCase = true) && arch in setOf("aarch64", "arm64") ->
            libs.jave.nativebin.osxm1
        os.startsWith("Mac", ignoreCase = true) ->
            libs.jave.nativebin.osx64
        os.startsWith("Linux", ignoreCase = true) && arch in setOf("aarch64", "arm64") ->
            libs.jave.nativebin.linux.arm64
        os.startsWith("Linux", ignoreCase = true) && arch == "arm" ->
            libs.jave.nativebin.linux.arm32
        os.startsWith("Linux", ignoreCase = true) ->
            libs.jave.nativebin.linux64
        else -> error("No bundled ffmpeg for $os/$arch")
    }
}

kotlin {
    jvmToolchain(21)

    compilerOptions {
        freeCompilerArgs.addAll(
            "-Xexpect-actual-classes"
        )
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi"
        )
    }

    android {
        namespace = NEWPIPE_APPLICATION_ID_NEW
        compileSdk {
            version = release(NEWPIPE_VERSION_SDK_COMPILE_MAJOR) {
                minorApiLevel = NEWPIPE_VERSION_SDK_COMPILE_MINOR
            }
        }
        minSdk {
            version = release(NEWPIPE_VERSION_SDK_MIN)
        }
        androidResources {
            enable = true
        }

        optimization {
            consumerKeepRules.apply {
                publish = true
                file("consumer-proguard-rules.pro")
            }
        }

        withHostTest {
            isIncludeAndroidResources = true
        }
        withDeviceTestBuilder {
            sourceSetTreeName = "test"
        }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }

    listOf(
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "ComposeApp"
            isStatic = true
        }
    }

    jvm()

    sourceSets {
        commonMain {
            kotlin.srcDir(buildConfigGenerator.map { it.destinationDir })
            dependencies {
                implementation(libs.jetbrains.compose.runtime)
                implementation(libs.jetbrains.compose.foundation)
                implementation(libs.jetbrains.compose.material3)
                implementation(libs.jetbrains.compose.ui)
                implementation(libs.jetbrains.compose.resources)
                implementation(libs.jetbrains.compose.preview)

                implementation(libs.jetbrains.lifecycle.viewmodel)

                // Use API as java compiler cannot see NavKey for some reason
                api(libs.jetbrains.navigation3.ui)
                implementation(libs.jetbrains.lifecycle.navigation3)
                implementation(libs.kotlinx.serialization.json)

                implementation(libs.koin.compose.navigation3)
                implementation(libs.koin.compose.viewmodel)
                implementation(libs.koin.annotations)

                implementation(libs.russhwolf.settings.core)
                implementation(libs.touchlab.kermit)

                // Image loading for thumbnails and avatars
                implementation(libs.coil.compose)
            }
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test.core)
            implementation(libs.jetbrains.compose.test.ui)
            implementation(libs.russhwolf.settings.test)
        }
        androidMain.dependencies {
            implementation(libs.jetbrains.compose.preview)
            implementation(libs.androidx.activity)
            implementation(libs.androidx.appcompat)
            implementation(libs.androidx.preference)
            implementation(libs.androidx.browser)
        }
        // The extraction engine and its HTTP stack are plain JVM libraries. They therefore can
        // only be used from the desktop jvm target, never from commonMain, which is also
        // compiled for iOS. See docs/ARCHITECTURE.md section 4.1.
        // The Android and iOS targets keep their own stubs until the implementation is moved
        // into a source set that is shared between all JVM flavours.
        jvmMain.dependencies {
            // PipePipeExtractor fork: carries SABR support for made-for-kids YouTube videos.
            // Desktop only — the Android side uses the upstream extractor (libs.newpipe.extractor).
            implementation(libs.pipepipe.extractor)
            // The kids-content playback fallback parses InnerTube player responses directly.
            implementation(libs.newpipe.nanojson)
            // org.json is compile-only in the PipePipeExtractor fork (Android provides it);
            // the desktop JVM has to carry it itself for the engine's parser paths.
            implementation(libs.org.json)
            implementation(libs.squareup.okhttp)

            // Fetcher for Coil, the image loading library used by the content lists
            implementation(libs.coil.network.okhttp)

            // libVLC bindings, used for the media playback of the desktop application
            implementation(libs.vlcj)

            // Static ffmpeg binary, used to merge a video-only stream and its audio file into a
            // single playable video file. Only the binary for the build host is packaged.
            implementation(libs.jave.core)
            implementation(javeNative)
        }
        val androidDeviceTest by getting {
            dependencies {
                implementation(libs.androidx.compose.test.ui.manifest)
                implementation(libs.androidx.compose.test.ui.junit)

                // Needed because androidx.compose.test.ui.junit pulls an older dependency
                // which crashes on new Android versions
                implementation(libs.androidx.test.espresso.core)
            }
        }
        val jvmTest by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.jetbrains.coroutines.test)
            }
        }
    }
}

dependencies {
    androidRuntimeClasspath(libs.jetbrains.compose.tooling)
}

aboutLibraries {
    export {
        outputFile = file("src/iosMain/resources/aboutlibraries.json")
        prettyPrint = true
        variant = "metadataIosMain"
        excludeFields.addAll("organization", "scm", "funding")
    }
}
