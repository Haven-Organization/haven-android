/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

/**
 * This will generate the plugin "io.element.android-common", applied to every project of the build, including the root one.
 *
 * It replaces the `allprojects {}` and `subprojects {}` blocks the root build script used to have: with Gradle project isolation, a
 * project can not configure another one, so each project has to apply this plugin itself. The other convention plugins already apply
 * it, so only the projects not using them have to apply it explicitly.
 */
import extension.configureCommonQualityChecks
import extension.configureCompileOptions
import extension.configureScreenshots
import extension.configureTests

plugins {
    id("dev.detekt")
    id("org.jlleitschuh.gradle.ktlint")
    id("org.owasp.dependencycheck")
}

configureCommonQualityChecks()
configureCompileOptions()
configureTests()
configureScreenshots()

// Haven: the SchildiChat rustcomponents fork (chat.schildi.rustcomponents) replaces the upstream Rust SDK.
// Upstream artifacts such as element-call bring org.matrix.rustcomponents transitively; drop it in every project
// so only one copy of the native library and FFI classes ends up in the app. (Here, and not in the root
// build.gradle.kts's `allprojects`, which Gradle project isolation doesn't allow.)
configurations.configureEach {
    exclude(group = "org.matrix.rustcomponents", module = "sdk-android")
}
