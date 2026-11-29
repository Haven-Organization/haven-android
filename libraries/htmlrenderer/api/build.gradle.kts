import extension.testCommonDependencies

/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

plugins {
    id("io.element.android-compose-library")
}

android {
    namespace = "io.element.android.libraries.htmlrenderer.api"
}

dependencies {
    api(projects.libraries.matrix.api)
    implementation(projects.libraries.designsystem)
    implementation(projects.libraries.uiCommon)
    implementation(projects.libraries.uiStrings)
    // Haven: custom emoji (inline mxc images)
    implementation(projects.libraries.matrixmedia.api)
    // Haven: formatted display names in pills (MSC4589)
    implementation(projects.libraries.matrixui)
    implementation(libs.coil.compose)

    api(libs.jsoup)

    testCommonDependencies(libs)
}
