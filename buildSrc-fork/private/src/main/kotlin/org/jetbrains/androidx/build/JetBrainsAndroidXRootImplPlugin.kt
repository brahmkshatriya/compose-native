/*
 * Copyright 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@file:Suppress("unused")

package org.jetbrains.androidx.build

import javax.inject.Inject
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.component.SoftwareComponentFactory
import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin

class JetBrainsAndroidXRootImplPlugin
@Inject
constructor(val componentFactory: SoftwareComponentFactory) : Plugin<Project> {
    override fun apply(project: Project) {
        JetBrainsPublication.configureGroupPrefix(project)

        project.allprojects { subproject ->
            // Apply capability rule to resolve conflicts between org.jetbrains.androidx.* and
            // androidx.*
            subproject.configureJetBrainsCapabilityResolution()
            subproject.configureComposeNativeSkikoResolution()
            subproject.configureDesktopNativeComposeSourceBuiltResolution()
            subproject.configureMacosSourceBuiltCompatibilityResolution()

            // TODO https://youtrack.jetbrains.com/issue/CMP-11110 Remove compromised root
            // certificate workaround after updating to Kotlin 2.5.0
            // Override the node version to fix https://youtrack.jetbrains.com/issue/CMP-11011
            // Workaround is from https://youtrack.jetbrains.com/issue/KT-90732
            subproject.plugins.withType<NodeJsPlugin>().configureEach {
                subproject.extensions.getByType(NodeJsEnvSpec::class.java).version.set("26.12.1")
            }
            subproject.plugins.withType<WasmNodeJsPlugin>().configureEach {
                subproject.extensions
                    .getByType(WasmNodeJsEnvSpec::class.java)
                    .version
                    .set("26.12.1")
            }

            subproject.tasks.configureEach {
                if (it.name == "kotlinStoreYarnLock") it.enabled = false
                if (it.name == "kotlinWasmStoreYarnLock") it.enabled = false
            }

            // Never cache test results
            subproject.tasks.withType<AbstractTestTask>().configureEach {
                it.outputs.upToDateWhen { false }
            }
        }

        project.rootProject.plugins.withId("org.jetbrains.kotlin.multiplatform") {
            project.rootProject.extensions.configure(
                org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension::class.java
            ) {
                // Manually fixing the version. It's a transitive dependency of karma (web test
                // runner).
                // It got updated automatically to 4.8.2, and k/js tests started to fail:
                // Error [ERR_SERVER_NOT_RUNNING]: Server is not running.
                //   at Server.close (node:net:2261:12)
                //    at Object.onceWrapper (node:events:634:28)
                //    at Server.emit (node:events:532:35)
                //    at emitCloseNT (node:net:2321:8)
                //    at process.processTicksAndRejections (node:internal/process/task_queues:81:21)
                it.resolution("socket.io", "4.8.1")
                // TODO: https://youtrack.jetbrains.com/issue/CMP-9479 - Consider using the newer
                // version, since it has this fix - https://github.com/socketio/socket.io/pull/5344
                // Then remove the workarounds (delays) in our karma configs. Search in the
                // config.js files for 3413540
            }
        }
    }
}

private fun Project.configureDesktopNativeComposeSourceBuiltResolution() {
    val sourceBuiltComposeModules =
        mapOf(
            "org.jetbrains.compose.animation:animation" to ":compose:animation:animation",
            "org.jetbrains.compose.animation:animation-core" to ":compose:animation:animation-core",
            "org.jetbrains.compose.animation:animation-graphics" to
                ":compose:animation:animation-graphics",
            "org.jetbrains.compose.components:components-resources" to
                ":compose:components:components-resources",
            "org.jetbrains.compose.foundation:foundation" to ":compose:foundation:foundation",
            "org.jetbrains.compose.foundation:foundation-layout" to
                ":compose:foundation:foundation-layout",
            "org.jetbrains.compose.material:material" to ":compose:material:material",
            "org.jetbrains.compose.material:material-ripple" to ":compose:material:material-ripple",
            "org.jetbrains.compose.material3:material3" to ":compose:material3:material3",
            "org.jetbrains.compose.material3:material3-ripple" to
                ":compose:material3:material3-ripple",
            "org.jetbrains.compose.runtime:runtime" to ":compose:runtime:runtime",
            "org.jetbrains.compose.runtime:runtime-annotation" to
                ":compose:runtime:runtime-annotation",
            "org.jetbrains.compose.runtime:runtime-retain" to ":compose:runtime:runtime-retain",
            "org.jetbrains.compose.runtime:runtime-saveable" to ":compose:runtime:runtime-saveable",
            "org.jetbrains.compose.ui:ui" to ":compose:ui:ui",
            "org.jetbrains.compose.ui:ui-backhandler" to ":compose:ui:ui-backhandler",
            "org.jetbrains.compose.ui:ui-geometry" to ":compose:ui:ui-geometry",
            "org.jetbrains.compose.ui:ui-graphics" to ":compose:ui:ui-graphics",
            "org.jetbrains.compose.ui:ui-skiko" to ":compose:ui:ui-skiko",
            "org.jetbrains.compose.ui:ui-text" to ":compose:ui:ui-text",
            "org.jetbrains.compose.ui:ui-unit" to ":compose:ui:ui-unit",
            "org.jetbrains.compose.ui:ui-util" to ":compose:ui:ui-util",
        )

    configurations.configureEach { configuration ->
        val lowerName = configuration.name.lowercase()
        val desktopNativeTarget =
            "linuxx64" in lowerName ||
                "linuxarm64" in lowerName ||
                "mingwx64" in lowerName ||
                "macosx64" in lowerName ||
                (isJetBrainsMacosNativeOnlyPublication() && "macosarm64" in lowerName)
        if (!desktopNativeTarget) return@configureEach

        configuration.resolutionStrategy.dependencySubstitution { substitutions ->
            sourceBuiltComposeModules.forEach { (coordinate, projectPath) ->
                substitutions
                    .substitute(substitutions.module(coordinate))
                    .using(substitutions.project(projectPath))
                    .because(
                        "Compile desktop Kotlin/Native against the in-tree Compose Native graph"
                    )
            }
        }
    }
}

private fun Project.configureMacosSourceBuiltCompatibilityResolution() {
    val sourceBuiltCompatibilityModules =
        mapOf(
            "androidx.collection:collection" to ":collection:collection",
            "org.jetbrains.androidx.collection:collection" to ":collection:collection",
            "androidx.compose.runtime:runtime" to ":compose:runtime:runtime",
            "org.jetbrains.compose.runtime:runtime" to ":compose:runtime:runtime",
            "androidx.compose.runtime:runtime-annotation" to ":compose:runtime:runtime-annotation",
            "org.jetbrains.compose.runtime:runtime-annotation" to
                ":compose:runtime:runtime-annotation",
            "androidx.compose.runtime:runtime-saveable" to ":compose:runtime:runtime-saveable",
            "org.jetbrains.compose.runtime:runtime-saveable" to ":compose:runtime:runtime-saveable",
            "androidx.compose.runtime:runtime-retain" to ":compose:runtime:runtime-retain",
            "androidx.lifecycle:lifecycle-common" to ":lifecycle:lifecycle-common",
            "org.jetbrains.androidx.lifecycle:lifecycle-common" to ":lifecycle:lifecycle-common",
            "androidx.lifecycle:lifecycle-runtime" to ":lifecycle:lifecycle-runtime",
            "org.jetbrains.androidx.lifecycle:lifecycle-runtime" to ":lifecycle:lifecycle-runtime",
            "androidx.lifecycle:lifecycle-runtime-compose" to
                ":lifecycle:lifecycle-runtime-compose",
            "org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose" to
                ":lifecycle:lifecycle-runtime-compose",
            "androidx.lifecycle:lifecycle-viewmodel" to ":lifecycle:lifecycle-viewmodel",
            "org.jetbrains.androidx.lifecycle:lifecycle-viewmodel" to
                ":lifecycle:lifecycle-viewmodel",
            "androidx.lifecycle:lifecycle-viewmodel-compose" to
                ":lifecycle:lifecycle-viewmodel-compose",
            "org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose" to
                ":lifecycle:lifecycle-viewmodel-compose",
            "androidx.lifecycle:lifecycle-viewmodel-savedstate" to
                ":lifecycle:lifecycle-viewmodel-savedstate",
            "org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-savedstate" to
                ":lifecycle:lifecycle-viewmodel-savedstate",
            "androidx.lifecycle:lifecycle-viewmodel-navigation3" to
                ":lifecycle:lifecycle-viewmodel-navigation3",
            "org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-navigation3" to
                ":lifecycle:lifecycle-viewmodel-navigation3",
            "androidx.navigation3:navigation3-runtime" to ":navigation3:navigation3-runtime",
            "org.jetbrains.androidx.navigation3:navigation3-runtime" to
                ":navigation3:navigation3-runtime",
            "androidx.navigation3:navigation3-ui" to ":navigation3:navigation3-ui",
            "org.jetbrains.androidx.navigation3:navigation3-ui" to ":navigation3:navigation3-ui",
            "androidx.navigationevent:navigationevent" to ":navigationevent:navigationevent",
            "androidx.navigationevent:navigationevent-compose" to
                ":navigationevent:navigationevent-compose",
            "androidx.savedstate:savedstate" to ":savedstate:savedstate",
            "org.jetbrains.androidx.savedstate:savedstate" to ":savedstate:savedstate",
            "androidx.savedstate:savedstate-compose" to ":savedstate:savedstate-compose",
            "org.jetbrains.androidx.savedstate:savedstate-compose" to
                ":savedstate:savedstate-compose",
        )

    configurations.configureEach { configuration ->
        val lowerName = configuration.name.lowercase()
        val sourceBuiltMacosConfiguration =
            "macosx64" in lowerName ||
                (isJetBrainsMacosNativeOnlyPublication() && "macosarm64" in lowerName)
        if (!sourceBuiltMacosConfiguration) return@configureEach
        configuration.resolutionStrategy.dependencySubstitution { substitutions ->
            sourceBuiltCompatibilityModules.forEach { (coordinate, projectPath) ->
                substitutions
                    .substitute(substitutions.module(coordinate))
                    .using(substitutions.project(projectPath))
                    .because("Keep source-built macOS variants on the in-tree dependency graph")
            }
        }
    }
}

private fun Project.configureComposeNativeSkikoResolution() {
    val nativeSkikoGroup =
        providers.gradleProperty("compose.native.skiko.group").orElse("dev.brahmkshatriya.skiko")
    val nativeSkikoVersion =
        providers.gradleProperty("compose.native.skiko.version").orElse("0.158.0")

    val desktopNativeRequested =
        ComposeProperties(this).targetPlatforms.any { platform ->
            platform in ComposePlatforms.LINUX_NATIVE ||
                platform in ComposePlatforms.WINDOWS_NATIVE ||
                platform in ComposePlatforms.MACOS_NATIVE
        }

    configurations.configureEach { configuration ->
        val lowerName = configuration.name.lowercase()
        val desktopNativeTarget =
            "linuxx64" in lowerName ||
                "linuxarm64" in lowerName ||
                "mingwx64" in lowerName ||
                "macosx64" in lowerName ||
                "macosarm64" in lowerName
        val sharedDesktopNativeMetadata =
            desktopNativeRequested &&
                ("nativemain" in lowerName ||
                    "linuxmain" in lowerName ||
                    "linuxwindowsmain" in lowerName ||
                    "macosmain" in lowerName)
        if (!desktopNativeTarget && !sharedDesktopNativeMetadata) {
            return@configureEach
        }
        configuration.resolutionStrategy.dependencySubstitution { substitutions ->
            val resolvedNativeGroup = nativeSkikoGroup.get()
            val resolvedNativeVersion = nativeSkikoVersion.get()
            for (module in listOf("skiko", "skiko-ganesh", "skiko-platform", "skiko-gpu", "skiko-ganesh-gpu-provider")) {
                substitutions
                    .substitute(substitutions.module("org.jetbrains.skiko:$module"))
                    .using(
                        substitutions.module(
                            "$resolvedNativeGroup:$module:$resolvedNativeVersion"
                        )
                    )
                    .because("Use Compose Native Skiko only for desktop Kotlin/Native")
            }
        }
    }
}
