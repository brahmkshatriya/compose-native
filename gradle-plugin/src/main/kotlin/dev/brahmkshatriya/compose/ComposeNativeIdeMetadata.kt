@file:OptIn(ExternalKotlinTargetApi::class)

package dev.brahmkshatriya.compose

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.ExternalKotlinTargetApi
import org.jetbrains.kotlin.gradle.idea.tcs.IdeaKotlinBinaryCoordinates
import org.jetbrains.kotlin.gradle.idea.tcs.IdeaKotlinClasspath
import org.jetbrains.kotlin.gradle.idea.tcs.IdeaKotlinDependency
import org.jetbrains.kotlin.gradle.idea.tcs.IdeaKotlinResolvedBinaryDependency
import org.jetbrains.kotlin.gradle.idea.tcs.extras.KlibExtra
import org.jetbrains.kotlin.gradle.idea.tcs.extras.klibExtra
import org.jetbrains.kotlin.gradle.idea.tcs.extras.sourcesClasspath
import org.jetbrains.kotlin.tooling.core.toMutableExtras

/**
 * Import root metadata archives as individual KLIBs with fragment identities, as KGP normally does.
 * An unresolved platform dependency must not replace a populated library with the same root name.
 * Desktop archives can also contain shared Kotlin fragments and expanded CInterop libraries; a JAR
 * classpath alone does not expose those to the IDE. Keep their published manifests unchanged and
 * leave missing platform dependencies visible.
 */
internal fun prepareForkIdeDependencies(
    dependencies: Set<IdeaKotlinDependency>,
    cacheDirectory: File,
    sourceSetName: String = COMMON_MAIN_SOURCE_SET,
): Set<IdeaKotlinDependency> {
    val existingMetadata =
        dependencies
            .filterIsInstance<IdeaKotlinResolvedBinaryDependency>()
            .filter { it.coordinates?.sourceSetName != null && it.classpath.isNotEmpty() }
            .mapNotNull { it.coordinates?.metadataIdentity() }
            .toSet()
    val desktop = sourceSetName == DESKTOP_NATIVE_MAIN_SOURCE_SET
    val fragments = ideMetadataFragmentsFor(sourceSetName)
    return dependencies.flatMapTo(linkedSetOf()) { dependency ->
        transformIdeDependency(
            dependency = dependency,
            existingMetadata = existingMetadata,
            cacheDirectory = cacheDirectory,
            sourceSetName = sourceSetName,
            desktop = desktop,
            fragments = fragments,
        )
    }
}

private fun transformIdeDependency(
    dependency: IdeaKotlinDependency,
    existingMetadata: Set<IdeaKotlinBinaryCoordinates>,
    cacheDirectory: File,
    sourceSetName: String,
    desktop: Boolean,
    fragments: Set<String>,
): List<IdeaKotlinDependency> {
    if (dependency !is IdeaKotlinResolvedBinaryDependency) return listOf(dependency)
    val coordinates = dependency.coordinates ?: return listOf(dependency)
    if (
        coordinates.sourceSetName != null ||
            !shouldExtractIdeMetadata(sourceSetName, coordinates.group, coordinates.module)
    ) {
        return listOf(dependency)
    }
    val alreadyHasFragmentMetadata =
        fragments.any { fragment ->
            coordinates.metadataIdentity(sourceSetName = fragment) in existingMetadata
        }
    val artifact = dependency.classpath.singleOrNull()
    if (artifact == null || !artifact.isFile || artifact.extension != "jar") {
        return if (alreadyHasFragmentMetadata) emptyList() else listOf(dependency)
    }
    val imported =
        extractIdeMetadataFragments(
            dependency = dependency,
            coordinates = coordinates,
            artifact = artifact,
            existingMetadata = existingMetadata,
            cacheDirectory = cacheDirectory,
            desktop = desktop,
            fragments = fragments,
        )
    return imported ?: if (alreadyHasFragmentMetadata) emptyList() else listOf(dependency)
}

private fun extractIdeMetadataFragments(
    dependency: IdeaKotlinResolvedBinaryDependency,
    coordinates: IdeaKotlinBinaryCoordinates,
    artifact: File,
    existingMetadata: Set<IdeaKotlinBinaryCoordinates>,
    cacheDirectory: File,
    desktop: Boolean,
    fragments: Set<String>,
): List<IdeaKotlinDependency>? =
    ZipFile(artifact).use { archive ->
        val kotlinFragments = fragments.filter { archive.getEntry("$it/default/manifest") != null }
        val interopPrefixes =
            if (desktop) interopManifestPrefixes(archive, fragments) else emptyList()
        if (kotlinFragments.isEmpty() && interopPrefixes.isEmpty()) return@use null
        val hash = sha256Hex(artifact)
        (kotlinFragments + interopPrefixes).mapNotNull { prefix ->
            extractFragmentDependency(
                archive = archive,
                artifact = artifact,
                dependency = dependency,
                coordinates = coordinates,
                existingMetadata = existingMetadata,
                cacheDirectory = cacheDirectory,
                hash = hash,
                prefix = prefix,
            )
        }
    }

private fun extractFragmentDependency(
    archive: ZipFile,
    artifact: File,
    dependency: IdeaKotlinResolvedBinaryDependency,
    coordinates: IdeaKotlinBinaryCoordinates,
    existingMetadata: Set<IdeaKotlinBinaryCoordinates>,
    cacheDirectory: File,
    hash: String,
    prefix: String,
): IdeaKotlinResolvedBinaryDependency? {
    val manifest =
        Properties().apply {
            archive.getInputStream(archive.getEntry("$prefix/default/manifest")).use(::load)
        }
    val interop = manifest.getProperty("interop") == "true"
    val extra = manifest.klibExtra()
    val fragmentCoordinates =
        if (interop) {
            interopFragmentCoordinates(extra)
        } else {
            coordinates.metadataIdentity(sourceSetName = prefix)
        }
    if (fragmentCoordinates.metadataIdentity() in existingMetadata) return null
    val output = cachedIdeMetadataKlib(artifact, cacheDirectory, hash, prefix)
    return dependency
        .copy(
            coordinates = fragmentCoordinates,
            classpath = IdeaKotlinClasspath(output),
            extras = dependency.extras.toMutableExtras(),
        )
        .apply { klibExtra = extra }
}

private fun interopManifestPrefixes(archive: ZipFile, fragments: Set<String>): List<String> =
    archive
        .entries()
        .asSequence()
        .map { it.name }
        .filter { name ->
            name.endsWith("/default/manifest") && fragments.any { name.startsWith("$it-cinterop/") }
        }
        .map { it.removeSuffix("/default/manifest") }
        .toList()

private fun interopFragmentCoordinates(extra: KlibExtra): IdeaKotlinBinaryCoordinates {
    val uniqueName = requireNotNull(extra.uniqueName)
    val targets = extra.commonizerNativeTargets ?: extra.nativeTargets.orEmpty()
    return IdeaKotlinBinaryCoordinates(
        group = uniqueName.substringBefore(":", "<unknown>"),
        module = uniqueName.substringAfter(":"),
        version = null,
        sourceSetName =
            targets.singleOrNull() ?: targets.joinToString(prefix = "(", postfix = ")"),
    )
}

private fun sha256Hex(artifact: File): String =
    MessageDigest.getInstance("SHA-256").digest(artifact.readBytes()).joinToString("") {
        "%02x".format(it)
    }

private fun IdeaKotlinBinaryCoordinates.metadataIdentity(
    sourceSetName: String? = this.sourceSetName
): IdeaKotlinBinaryCoordinates =
    IdeaKotlinBinaryCoordinates(
        group = group,
        module = module,
        version = version,
        sourceSetName = sourceSetName,
    )

private fun cachedIdeMetadataKlib(
    artifact: File,
    cacheDirectory: File,
    hash: String,
    prefix: String,
): File {
    val name = prefix.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    val output = cacheDirectory.resolve("${artifact.nameWithoutExtension}-$hash-$name.klib")
    if (!output.isFile) {
        cacheDirectory.mkdirs()
        val temporary = File.createTempFile("metadata", ".klib", cacheDirectory)
        try {
            writeMetadataKlib(artifact, temporary, prefix)
            Files.move(
                temporary.toPath(),
                output.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            temporary.delete()
        }
    }
    return output
}

private fun Properties.klibExtra(): KlibExtra =
    KlibExtra(
        builtInsPlatform = getProperty("builtins_platform"),
        uniqueName = getProperty("unique_name"),
        shortName = getProperty("short_name"),
        packageFqName = getProperty("package"),
        nativeTargets = getProperty("native_targets")?.split(' ')?.filter(String::isNotBlank),
        commonizerNativeTargets =
            getProperty("commonizer_native_targets")?.split(' ')?.filter(String::isNotBlank),
        commonizerTarget = getProperty("commonizer_target"),
        isInterop = getProperty("interop")?.toBoolean(),
    )

private fun shouldExtractIdeMetadata(
    sourceSetName: String,
    group: String,
    module: String,
): Boolean =
    when (sourceSetName) {
        COMMON_MAIN_SOURCE_SET -> isCommonComposeIdeDependency(group, module)
        SKIA_MAIN_SOURCE_SET ->
            isCommonComposeIdeDependency(group, module) ||
                isSkiaBackendIdeDependency(group, module)
        DESKTOP_NATIVE_MAIN_SOURCE_SET ->
            group.startsWith(COMPOSE_FORK_GROUP_PREFIX) ||
                (group == OFFICIAL_COMPOSE_COMPONENTS_GROUP &&
                    module == COMPONENTS_RESOURCES_MODULE)
        else -> false
    }

private fun ideMetadataFragmentsFor(sourceSetName: String): Set<String> =
    when (sourceSetName) {
        DESKTOP_NATIVE_MAIN_SOURCE_SET -> DESKTOP_IDE_METADATA_FRAGMENTS
        SKIA_MAIN_SOURCE_SET -> SKIA_IDE_METADATA_FRAGMENTS
        else -> setOf(COMMON_MAIN_SOURCE_SET)
    }

// Fragments shared by every Skia-backed target (desktop Native, iOS, web, and optional JVM).
private val SKIA_IDE_METADATA_FRAGMENTS =
    setOf(
        COMMON_MAIN_SOURCE_SET,
        "nonAndroidMain",
        "skikoMain",
        "jbMain",
    )

// These fragments are shared by all native desktop targets. OS-specific fragments stay with KGP's
// target-aware resolvers; importing a Linux leaf library here would expose it on Windows and macOS.
private val DESKTOP_IDE_METADATA_FRAGMENTS =
    setOf(
        COMMON_MAIN_SOURCE_SET,
        "nonJvmMain",
        "nonAndroidMain",
        "nonAndroidExcludingWebMain",
        "nativeMain",
        "skikoMain",
        "skikoBackendMain",
        "jbMain",
        DESKTOP_NATIVE_MAIN_SOURCE_SET,
    )

internal fun propagateRootSourcesToTransformedDependencies(
    dependencies: Set<IdeaKotlinDependency>
) {
    val resolvedDependencies = dependencies.filterIsInstance<IdeaKotlinResolvedBinaryDependency>()
    val rootSourcesByModule =
        resolvedDependencies
            .filter { dependency ->
                val coordinates = dependency.coordinates ?: return@filter false
                coordinates.sourceSetName == null &&
                    coordinates.group.startsWith(COMPOSE_FORK_GROUP_PREFIX) &&
                    dependency.sourcesClasspath.isNotEmpty()
            }
            .groupBy(::moduleCoordinates)

    resolvedDependencies.forEach { dependency ->
        val coordinates = dependency.coordinates ?: return@forEach
        if (
            coordinates.sourceSetName == null ||
                !coordinates.group.startsWith(COMPOSE_FORK_GROUP_PREFIX)
        ) {
            return@forEach
        }
        rootSourcesByModule[moduleCoordinates(dependency)].orEmpty().forEach { rootDependency ->
            dependency.sourcesClasspath.addAll(rootDependency.sourcesClasspath)
        }
    }
}

private data class ModuleCoordinates(val group: String, val module: String, val version: String?)

private fun moduleCoordinates(dependency: IdeaKotlinResolvedBinaryDependency): ModuleCoordinates {
    val coordinates = requireNotNull(dependency.coordinates)
    return ModuleCoordinates(
        group = coordinates.group,
        module = coordinates.module,
        version = coordinates.version,
    )
}
