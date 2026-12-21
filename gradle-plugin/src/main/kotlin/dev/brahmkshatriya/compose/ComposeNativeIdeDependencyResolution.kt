@file:OptIn(ExternalKotlinTargetApi::class)

package dev.brahmkshatriya.compose

import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.Dependency
import org.gradle.api.artifacts.component.ModuleComponentSelector
import org.gradle.api.attributes.Attribute
import org.jetbrains.kotlin.gradle.ExternalKotlinTargetApi
import org.jetbrains.kotlin.gradle.idea.tcs.IdeaKotlinDependency
import org.jetbrains.kotlin.gradle.idea.tcs.IdeaKotlinResolvedBinaryDependency
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.plugin.ide.IdeAdditionalArtifactResolver
import org.jetbrains.kotlin.gradle.plugin.ide.IdeDependencyResolver
import org.jetbrains.kotlin.gradle.plugin.ide.IdeDependencyTransformer
import org.jetbrains.kotlin.gradle.plugin.ide.IdeMultiplatformImport
import org.jetbrains.kotlin.gradle.plugin.ide.dependencyResolvers.IdeBinaryDependencyResolver

/**
 * Adds the dependencies from KGP's resolvable metadata configurations to the IDE model.
 *
 * Compose Native deliberately mixes forked and official Compose modules. KGP's transformed metadata
 * resolver can lose transitive official modules when another module in the graph is substituted to
 * the fork. Compilation still works because it uses the complete Gradle configuration, while
 * Android Studio receives the incomplete transformed-metadata model. Resolving the same
 * configuration as ordinary Kotlin compile binaries preserves those modules. The delegate
 * contributes official Compose UI metadata and the forked common families used by Foundation and
 * Material, including the non-Android metadata used by skiaTargetMain. For desktopNativeMain it
 * also contributes the complete shared metadata graph of its declared dependencies, including
 * exported dependencies of project dependencies. KGP's normal resolvers remain responsible for
 * project source dependencies and platform KLIBs.
 */
internal fun Project.configureIdeDependencyResolution() {
    pluginManager.withPlugin(KOTLIN_MULTIPLATFORM_PLUGIN_ID) {
        val officialStrategy =
            IdeBinaryDependencyResolver.ArtifactResolutionStrategy.ResolvableConfiguration(
                configurationSelector = { sourceSet ->
                    configurations.getByName("${sourceSet.name}ResolvableDependenciesMetadata")
                }
            )
        val forkStrategy =
            IdeBinaryDependencyResolver.ArtifactResolutionStrategy.ResolvableConfiguration(
                configurationSelector = { sourceSet ->
                    composeNativeIdeMetadataConfiguration(sourceSet.name)
                }
            )
        val ideImport = IdeMultiplatformImport.instance(this)
        ideImport.registerDependencyResolver(
            ComposeNativeIdeDependencyResolver(
                project = this,
                officialDelegate =
                    IdeBinaryDependencyResolver(KOTLIN_COMPILE_BINARY_TYPE, officialStrategy),
                forkDelegate = IdeBinaryDependencyResolver(KOTLIN_COMPILE_BINARY_TYPE, forkStrategy),
            ),
            IdeMultiplatformImport.SourceSetConstraint { sourceSet ->
                sourceSet.name == COMMON_MAIN_SOURCE_SET ||
                    sourceSet.name == SKIA_MAIN_SOURCE_SET ||
                    sourceSet.name == DESKTOP_NATIVE_MAIN_SOURCE_SET
            },
            IdeMultiplatformImport.DependencyResolutionPhase.PostDependencyResolution,
            IdeMultiplatformImport.Priority.high,
        )
        ideImport.registerDependencyTransformer(
            IdeDependencyTransformer { sourceSet, dependencies ->
                prepareForkIdeDependencies(
                    dependencies,
                    layout.buildDirectory.dir("composeNativeIdeMetadata").get().asFile,
                    sourceSet.name,
                )
            },
            IdeMultiplatformImport.SourceSetConstraint { sourceSet ->
                sourceSet.name == COMMON_MAIN_SOURCE_SET ||
                    sourceSet.name == SKIA_MAIN_SOURCE_SET ||
                    sourceSet.name == DESKTOP_NATIVE_MAIN_SOURCE_SET
            },
            IdeMultiplatformImport.DependencyTransformationPhase.FreeDependencyTransformationPhase,
        )
        ideImport.registerAdditionalArtifactResolver(
            IdeAdditionalArtifactResolver { sourceSet, dependencies ->
                if (sourceSet.name == DESKTOP_NATIVE_MAIN_SOURCE_SET) {
                    propagateRootSourcesToTransformedDependencies(dependencies)
                }
            },
            IdeMultiplatformImport.SourceSetConstraint { sourceSet ->
                sourceSet.name == DESKTOP_NATIVE_MAIN_SOURCE_SET
            },
            IdeMultiplatformImport.AdditionalArtifactResolutionPhase
                .PostAdditionalArtifactResolution,
            IdeMultiplatformImport.Priority.high,
        )
    }
}

private class ComposeNativeIdeDependencyResolver(
    private val project: Project,
    private val officialDelegate: IdeDependencyResolver,
    private val forkDelegate: IdeDependencyResolver,
) : IdeDependencyResolver {
    override fun resolve(sourceSet: KotlinSourceSet): Set<IdeaKotlinDependency> {
        val result = linkedSetOf<IdeaKotlinDependency>()
        if (
            sourceSet.name == SKIA_MAIN_SOURCE_SET ||
                sourceSet.name == COMMON_MAIN_SOURCE_SET && project.hasCommonForkDependency()
        ) {
            officialDelegate.resolve(sourceSet).filterTo(result) { dependency ->
                if (dependency !is IdeaKotlinResolvedBinaryDependency) return@filterTo false
                val coordinates = dependency.coordinates ?: return@filterTo false
                isCommonComposeIdeDependency(coordinates.group, coordinates.module) ||
                    sourceSet.name == SKIA_MAIN_SOURCE_SET &&
                        isSkiaBackendIdeDependency(coordinates.group, coordinates.module)
            }
        }
        if (
            sourceSet.name == DESKTOP_NATIVE_MAIN_SOURCE_SET && project.composeForkVersion() != null
        ) {
            forkDelegate.resolve(sourceSet).filterTo(result, ::isResolvedBinaryDependency)
        }
        return result
    }
}

private fun Project.hasCommonForkDependency(): Boolean =
    configurations
        .matching { it.name.startsWith(COMMON_MAIN_DEPENDENCY_CONFIGURATION_PREFIX) }
        .flatMap { it.dependencies }
        .any { it.group?.startsWith(COMPOSE_FORK_GROUP_PREFIX) == true }

internal fun isCommonComposeIdeDependency(group: String, module: String): Boolean =
    isOfficialCommonIdeDependency(group, module) || isCrossPlatformForkModule(group, module)

internal fun isSkiaBackendIdeDependency(group: String, module: String): Boolean =
    group == "org.jetbrains.skiko" || group == OFFICIAL_COMPOSE_UI_GROUP && module == "ui-skiko"

internal fun isOfficialCommonIdeDependency(group: String, module: String): Boolean =
    when {
        group.startsWith(OFFICIAL_COMPOSE_GROUP_PREFIX) ->
            !(group == OFFICIAL_COMPOSE_UI_GROUP && module in PLATFORM_ONLY_COMPOSE_UI_MODULES)
        group.startsWith(OFFICIAL_ANDROIDX_GROUP_PREFIX) -> true
        group.startsWith(ANDROIDX_GROUP_PREFIX) -> true
        else -> false
    }

private fun isResolvedBinaryDependency(dependency: IdeaKotlinDependency): Boolean =
    dependency is IdeaKotlinResolvedBinaryDependency

internal fun Project.composeNativeIdeMetadataConfiguration(sourceSetName: String): Configuration {
    val version = composeForkVersion() ?: return configurations.detachedConfiguration()
    val modules = FORK_DESKTOP_IDE_MODULES
    val desktopDependencyNotations =
        if (sourceSetName == DESKTOP_NATIVE_MAIN_SOURCE_SET) {
            (officialComposeVersion() ?: ComposeNativeUpstreamVersions.compose("components"))
                ?.let { officialVersion ->
                    listOf(
                        "$OFFICIAL_COMPOSE_COMPONENTS_GROUP:$COMPONENTS_RESOURCES_MODULE:$officialVersion"
                    )
                }
                .orEmpty()
        } else {
            emptyList()
        }
    val dependencyNotations =
        (modules.map { (family, module) -> "$COMPOSE_FORK_GROUP_PREFIX$family:$module:$version" } +
                desktopDependencyNotations)
            .distinct()
    val configuration =
        configurations.detachedConfiguration(
            *(dependencyNotations.map(dependencies::create) +
                    if (sourceSetName == DESKTOP_NATIVE_MAIN_SOURCE_SET) {
                        desktopNativeDirectDependencies()
                    } else {
                        emptyList()
                    })
                .toTypedArray()
        )
    val commonMetadata =
        configurations.getByName("${COMMON_MAIN_SOURCE_SET}ResolvableDependenciesMetadata")
    copyAttributes(from = commonMetadata, to = configuration)
    configuration.resolutionStrategy.eachDependency { details ->
        val requestedGroup = details.requested.group
        val requestedModule = details.requested.name
        val requestedForkModule =
            requestedGroup
                .takeIf { it.startsWith(COMPOSE_FORK_GROUP_PREFIX) }
                ?.removePrefix(COMPOSE_FORK_GROUP_PREFIX)
                ?.let { family -> family to requestedModule }

        if (requestedForkModule != null && requestedForkModule !in FORK_DESKTOP_IDE_MODULES) {
            officialMetadataCoordinateOrNull(requestedGroup, requestedModule)?.let { coordinate ->
                details.useTarget(coordinate)
                details.because(
                    "Keep incidental Compose Native IDE support dependencies on official coordinates"
                )
                return@eachDependency
            }
        }

        if (requestedGroup.startsWith(COMPOSE_FORK_GROUP_PREFIX)) {
            details.useVersion(version)
            details.because("Keep Compose Native IDE metadata modules on one release")
        }

        if (
            requestedGroup == OFFICIAL_COMPOSE_RUNTIME_GROUP &&
                requestedModule in REDIRECTED_IDE_RUNTIME_MODULES
        ) {
            nativeRedirectImplementationCoordinateOrNull(requestedGroup, requestedModule)?.let {
                coordinate ->
                details.useTarget(coordinate)
                details.because("Use upstream Runtime implementation coordinates in the IDE model")
            }
        }
    }
    val nativeMetadataSubstitutions = nativeMetadataSubstitutionsFor(version)
    configuration.resolutionStrategy.dependencySubstitution { rules ->
        rules.all { details ->
            val selector = details.requested as? ModuleComponentSelector ?: return@all
            nativeMetadataSubstitutions["${selector.group}:${selector.module}"]?.let { substitution
                ->
                details.useTarget(substitution.forkCoordinate)
            }
        }
    }
    return configuration
}

private fun Project.desktopNativeDirectDependencies(): List<Dependency> =
    configurations
        .matching { configuration ->
            configuration.name == "${DESKTOP_NATIVE_MAIN_SOURCE_SET}Api" ||
                configuration.name == "${DESKTOP_NATIVE_MAIN_SOURCE_SET}Implementation" ||
                configuration.name == "${DESKTOP_NATIVE_MAIN_SOURCE_SET}CompileOnly"
        }
        .flatMap { configuration -> configuration.dependencies }
        .map(Dependency::copy)

private fun Project.officialComposeVersion(): String? =
    rootProject.allprojects
        .flatMap { project -> project.configurations.flatMap { it.dependencies } }
        .mapNotNull { dependency ->
            dependency.version?.takeIf(String::isNotBlank)?.takeIf {
                dependency.group?.startsWith(OFFICIAL_COMPOSE_GROUP_PREFIX) == true
            }
        }
        .distinct()
        .singleOrNull()

internal fun Project.composeForkVersion(): String? {
    val sourceSetPrefixes =
        listOf(COMMON_MAIN_DEPENDENCY_CONFIGURATION_PREFIX, DESKTOP_NATIVE_MAIN_SOURCE_SET)
    return configurations
        .matching { configuration -> sourceSetPrefixes.any(configuration.name::startsWith) }
        .flatMap { it.dependencies }
        .mapNotNull { dependency ->
            dependency.version?.takeIf(String::isNotBlank)?.takeIf {
                dependency.group?.startsWith(COMPOSE_FORK_GROUP_PREFIX) == true
            }
        }
        .distinct()
        .singleOrNull()
}

private fun copyAttributes(from: Configuration, to: Configuration) {
    from.attributes.keySet().forEach { attribute -> copyAttribute(attribute, from, to) }
}

@Suppress("UNCHECKED_CAST")
private fun copyAttribute(attribute: Attribute<*>, from: Configuration, to: Configuration) {
    val typedAttribute = attribute as Attribute<Any>
    from.attributes.getAttribute(typedAttribute)?.let { value ->
        to.attributes.attribute(typedAttribute, value)
    }
}

private const val KOTLIN_COMPILE_BINARY_TYPE = "KOTLIN_COMPILE"
internal const val COMMON_MAIN_SOURCE_SET = "commonMain"
internal const val SKIA_MAIN_SOURCE_SET = "skiaTargetMain"
internal const val DESKTOP_NATIVE_MAIN_SOURCE_SET = "desktopNativeMain"
private const val COMMON_MAIN_DEPENDENCY_CONFIGURATION_PREFIX = "commonMain"
internal const val COMPOSE_FORK_GROUP_PREFIX = "dev.brahmkshatriya.compose."
private const val OFFICIAL_COMPOSE_UI_GROUP = "org.jetbrains.compose.ui"
private const val OFFICIAL_COMPOSE_RUNTIME_GROUP = "org.jetbrains.compose.runtime"
internal const val OFFICIAL_COMPOSE_COMPONENTS_GROUP = "org.jetbrains.compose.components"
internal const val COMPONENTS_RESOURCES_MODULE = "components-resources"
private val PLATFORM_ONLY_COMPOSE_UI_MODULES = setOf("ui-uikit", "ui-skiko")
private val REDIRECTED_IDE_RUNTIME_MODULES =
    setOf("runtime", "runtime-annotation", "runtime-retain", "runtime-saveable")
private val FORK_DESKTOP_IDE_MODULES =
    setOf(
        "animation" to "animation",
        "animation" to "animation-core",
        "animation" to "animation-graphics",
        "foundation" to "foundation",
        "foundation" to "foundation-layout",
        "material" to "material",
        "material" to "material-ripple",
        "material3" to "material3",
        "desktop" to "desktop-native",
        "runtime" to "runtime",
        "runtime" to "runtime-saveable",
        "ui" to "ui",
        "ui" to "ui-backhandler",
        "ui" to "ui-geometry",
        "ui" to "ui-graphics",
        "ui" to "ui-skiko",
        "ui" to "ui-text",
        "ui" to "ui-unit",
        "ui" to "ui-util",
    )
