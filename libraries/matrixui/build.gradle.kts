import extension.setupDependencyInjection
import extension.testCommonDependencies

/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2022-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

plugins {
    id("io.element.android-compose-library")
    id("kotlin-parcelize")
}

android {
    namespace = "io.element.android.libraries.matrix.ui"
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

setupDependencyInjection(generateNodeFactories = false)

dependencies {
    implementation(projects.libraries.di)
    implementation(projects.schildi.lib) // Haven: the formatted display names setting
    implementation(projects.libraries.architecture)
    implementation(projects.libraries.androidutils)
    implementation(projects.libraries.matrix.api)
    implementation(projects.libraries.preferences.api) // Haven: Notifications' read receipts, public or private as set
    implementation(projects.libraries.push.api) // Haven: clearing a room's shown notifications once read
    implementation(projects.libraries.matrixmedia.api)
    implementation(projects.libraries.designsystem)
    implementation(projects.libraries.core)
    implementation(projects.libraries.uiStrings)
    implementation(projects.libraries.testtags)
    implementation(libs.coil.compose)
    // Haven: global profiles' formatted display names
    implementation(platform(libs.network.okhttp.bom))
    implementation(libs.network.okhttp)
    implementation(libs.matrix.richtexteditor)
    implementation(projects.libraries.previewutils)

    testCommonDependencies(libs, true)
    testImplementation(projects.libraries.matrix.test)
}
