/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
import extension.buildConfigFieldBoolean
import extension.havenRuffle

plugins {
    id("io.element.android-compose-library")
    id("kotlin-parcelize")
}

android {
    namespace = "io.element.android.features.widgets.api"

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        // Haven: whether the build has Ruffle, to play Flash games (see plugins' extension/Ruffle.kt)
        buildConfigFieldBoolean(name = "HAS_RUFFLE", value = havenRuffle().isNotEmpty())
    }
}

dependencies {
    implementation(projects.libraries.architecture)
    implementation(projects.libraries.matrix.api)
    api(projects.features.social.api)
}
