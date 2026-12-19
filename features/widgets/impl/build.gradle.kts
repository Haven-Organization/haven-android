/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
import extension.FetchRuffleTask
import extension.havenRuffle
import extension.setupDependencyInjection

plugins {
    id("io.element.android-compose-library")
    id("kotlin-parcelize")
}

android {
    namespace = "io.element.android.features.widgets.impl"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

setupDependencyInjection()

// Haven: Ruffle, the Flash player, in the app's assets when the build has it (HAVEN_RUFFLE, see plugins' extension/Ruffle.kt)
val ruffleSpec = havenRuffle()
if (ruffleSpec.isNotEmpty()) {
    val fetchRuffle = tasks.register<FetchRuffleTask>("fetchRuffle") {
        ruffle.set(ruffleSpec)
        outputDirectory.set(layout.buildDirectory.dir("generated/haven/ruffle"))
    }
    androidComponents {
        onVariants { variant ->
            variant.sources.assets?.addGeneratedSourceDirectory(fetchRuffle, FetchRuffleTask::outputDirectory)
        }
    }
}

dependencies {
    api(projects.features.widgets.api)
    implementation(projects.features.social.api)
    implementation(projects.features.enterprise.api) // Haven: AppStartupHook
    implementation(projects.libraries.androidutils)
    implementation(projects.libraries.core)
    implementation(projects.libraries.architecture)
    implementation(projects.libraries.matrix.api)
    implementation(projects.libraries.matrixmedia.api)
    implementation(projects.libraries.designsystem)
    implementation(projects.libraries.uiStrings)
    implementation(projects.libraries.sessionStorage.api)
    implementation(projects.schildi.lib)
    implementation(libs.androidx.webkit)
    implementation(libs.coil.compose)
    implementation(platform(libs.network.okhttp.bom))
    implementation(libs.network.okhttp)
    implementation(libs.serialization.json)

    testImplementation(libs.coroutines.test)
    testImplementation(projects.libraries.matrix.test) // Haven
    testImplementation(libs.test.junit)
    testImplementation(libs.test.truth)
    // Haven: the widget API's JSON (org.json, from Robolectric's Android)
    testImplementation(libs.test.robolectric)
}
