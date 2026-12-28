/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
import extension.BundleAppsTask
import extension.havenBundledApps
import extension.setupDependencyInjection

plugins {
    id("io.element.android-compose-library")
    id("kotlin-parcelize")
}

android {
    namespace = "io.element.android.features.social.impl"
}

setupDependencyInjection()

// Haven: the widgets and games built into the app, when the build has any (HAVEN_BUNDLED_APPS, see plugins' extension/BundledApps.kt)
val bundledAppsFolder = havenBundledApps()
if (bundledAppsFolder != null) {
    val bundleApps = tasks.register<BundleAppsTask>("bundleApps") {
        folder.set(bundledAppsFolder)
        outputDirectory.set(layout.buildDirectory.dir("generated/haven/bundledApps"))
        // Widgets made from their repositories (an entry's "export"): the newest commit is looked up on every build, and kept
        // (In the root project's build folder, read through the project isolation API)
        cacheDirectory.set(isolated.rootProject.projectDirectory.dir("build/haven-bundled-sites"))
        python.set(providers.environmentVariable("HAVEN_PYTHON").orElse("python3"))
    }
    androidComponents {
        onVariants { variant ->
            variant.sources.assets?.addGeneratedSourceDirectory(bundleApps, BundleAppsTask::outputDirectory)
        }
    }
}

dependencies {
    api(projects.features.social.api)
    implementation(projects.features.joinroom.api)
    implementation(projects.libraries.mediaviewer.api)
    // Haven: posts' audio player (see SocialAudioPlayer)
    implementation(libs.androidx.media3.common)
    implementation(projects.appnav)
    implementation(projects.features.roomdirectory.api)
    implementation(projects.services.analytics.api)
    implementation(projects.libraries.core)
    implementation(projects.libraries.architecture)
    implementation(projects.libraries.matrix.api)
    implementation(projects.services.appnavstate.api)
    implementation(projects.libraries.matrixui)
    implementation(projects.libraries.matrixmedia.api)
    implementation(projects.libraries.mediaplayer.impl) // Haven: the background audio player, for post audio
    implementation(projects.libraries.designsystem)
    implementation(projects.libraries.uiStrings)
    implementation(projects.libraries.emoji.api)
    implementation(projects.libraries.htmlrenderer.api)
    // Haven: avatars, profile names and formatted names in posts' user pills
    implementation(projects.libraries.textcomposer.impl)
    // Haven: emoji-only posts (its Unicode emoji check)
    implementation(projects.schildi.matrixsdk)
    implementation(projects.schildi.theme) // Haven: the media viewer's dark theme, for the Media tab's post controls over it
    // The stock message reaction pills and reaction summary sheet, reused for posts' reactions shelf (like Haven Desktop).
    implementation(projects.features.messages.impl)
    // Element X's poll card, for posts that are polls.
    implementation(projects.features.poll.api)
    implementation(projects.libraries.dateformatter.api)
    implementation(projects.libraries.preferences.api)
    // Quote posts with an attachment: media pre-processing and sending.
    implementation(projects.libraries.mediaupload.api)
    implementation(projects.libraries.androidutils) // Haven: OutgoingFiles, for quote posts' attachments
    implementation(platform(libs.network.okhttp.bom))
    implementation(libs.network.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.jsoup)

    // Haven: the apps' account data and bundled apps (org.json, from Robolectric's Android)
    testImplementation(libs.test.junit)
    testImplementation(libs.test.truth)
    testImplementation(libs.test.robolectric)
    // Haven: the account data store's own settings (the server's account data from a MockWebServer)
    testImplementation(libs.coroutines.test)
    testImplementation(projects.libraries.matrix.test)
    testImplementation(libs.network.mockwebserver)
}
