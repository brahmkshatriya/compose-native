package dev.brahmkshatriya.compose

import org.gradle.api.Project

internal fun Project.enableRequestedCoordinateMatching() {
    pluginManager.withPlugin(KOTLIN_MULTIPLATFORM_PLUGIN_ID) {
        if (kotlinMultiplatformPluginVersion().requiresRequestedCoordinateMatchingFlag()) {
            extensions.extraProperties.set(KMP_MATCH_REQUESTED_COORDINATES_PROPERTY, true)
        }
    }
}

internal fun Project.kotlinMultiplatformPluginVersion(): String? =
    plugins.findPlugin(KOTLIN_MULTIPLATFORM_PLUGIN_ID)?.javaClass?.`package`?.implementationVersion

internal fun String?.requiresRequestedCoordinateMatchingFlag(): Boolean =
    isKotlinBelow(major = 2, minor = 4)

internal fun String?.supportsMacosX64Target(): Boolean = isKotlinBelow(major = 2, minor = 5)

private fun String?.isKotlinBelow(major: Int, minor: Int): Boolean {
    if (this == null) return true
    val components = substringBefore('-').split('.')
    val parsedMajor = components.getOrNull(0)?.toIntOrNull() ?: return true
    val parsedMinor = components.getOrNull(1)?.toIntOrNull() ?: return true
    return parsedMajor < major || (parsedMajor == major && parsedMinor < minor)
}

internal const val KOTLIN_MULTIPLATFORM_PLUGIN_ID = "org.jetbrains.kotlin.multiplatform"

private const val KMP_MATCH_REQUESTED_COORDINATES_PROPERTY =
    "kotlin.internal.kmp.allowMatchingByRequestedCoordinatesInMetadataTransformations"
