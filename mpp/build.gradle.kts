import org.jetbrains.androidx.build.ComposePublishingTask
import org.jetbrains.androidx.build.ComposePlatforms
import org.jetbrains.androidx.build.ComposeProperties
import org.jetbrains.androidx.build.JetBrainsPublication

val parsedComposeProperties = ComposeProperties(project)
val requestedRegisteredComponents =
    JetBrainsPublication.platformGraphComponents.filter { component ->
        component.supportedPlatforms.any { it in parsedComposeProperties.targetPlatforms }
    }
val publishesForkRoots =
    gradle.startParameter.taskNames.any { taskName ->
        val simpleName = taskName.substringAfterLast(':')
        simpleName == "publishComposeForkRootsToMavenLocal" ||
            simpleName == "publishComposeJvmForkRootsToMavenLocal"
    }

// Publication tasks inspect target-specific tasks from the projects they publish. Each release
// shard should evaluate only the projects it actually publishes so unrelated
// platform projects do not get configured or built. Fork KMP roots need the complete native
// publication graph, but not unrelated Compose projects such as ui-tooling that may have no target
// under the root-publication platform filter.
val projectsRequiredForPublication =
    when {
        publishesForkRoots ->
            JetBrainsPublication.nativeComponents
                .mapNotNull { rootProject.findProject(it.path) }
                .toSet()
        parsedComposeProperties.targetPlatforms == setOf(ComposePlatforms.Desktop) ->
            JetBrainsPublication.jvmComponents.mapNotNull { rootProject.findProject(it.path) }.toSet()
        parsedComposeProperties.targetPlatforms.isNotEmpty() &&
            parsedComposeProperties.targetPlatforms.all {
                it in (ComposePlatforms.LINUX_NATIVE + ComposePlatforms.WINDOWS_NATIVE)
            } ->
            JetBrainsPublication.nativeComponents.mapNotNull { rootProject.findProject(it.path) }.toSet()
        parsedComposeProperties.targetPlatforms.isNotEmpty() &&
            parsedComposeProperties.targetPlatforms.all { it in ComposePlatforms.IOS } ->
            JetBrainsPublication.iosComponents.mapNotNull { rootProject.findProject(it.path) }.toSet()
        parsedComposeProperties.targetPlatforms.isNotEmpty() &&
            parsedComposeProperties.targetPlatforms.all { it in ComposePlatforms.MACOS_NATIVE } ->
            JetBrainsPublication.macosComponents.mapNotNull { rootProject.findProject(it.path) }.toSet()
        parsedComposeProperties.targetPlatforms.isNotEmpty() &&
            parsedComposeProperties.targetPlatforms.all {
                it in (ComposePlatforms.ANDROID + ComposePlatforms.WEB)
            } ->
            requestedRegisteredComponents
                .mapNotNull { rootProject.findProject(it.path) }
                .toSet()
        else -> rootProject.allprojects - project
    }
projectsRequiredForPublication.forEach { publicationProject ->
    evaluationDependsOn(publicationProject.path)
}

val libraryToComponents = JetBrainsPublication.libraryToComponents
val Project.composeComponent get() = JetBrainsPublication.projectPathToComponent[path]

tasks.register("publishComposeJb", ComposePublishingTask::class) {
    group = "Compose Multiplatform"
    repository = "MavenRepository"
    composeProperties = parsedComposeProperties

    libraries.forEach {
        libraryToComponents[it]?.forEach { publish(rootProject, it) }
    }
}

tasks.register("publishComposeJbToMavenLocal", ComposePublishingTask::class) {
    group = "Compose Multiplatform"
    repository = "MavenLocal"
    composeProperties = parsedComposeProperties

    libraries.forEach {
        libraryToComponents[it]?.forEach { publish(rootProject, it) }
    }
}

tasks.register("publishComposeNativeToMavenLocal", ComposePublishingTask::class) {
    group = "Compose Multiplatform"
    description = "Publishes the complete desktop-native target graph to Maven Local"
    repository = "MavenLocal"
    composeProperties = parsedComposeProperties

    JetBrainsPublication.nativeComponents.forEach {
        publishPlatformsOnly(rootProject, it)
    }
}

tasks.register("publishComposeForkPlatformsToMavenLocal", ComposePublishingTask::class) {
    group = "Compose Multiplatform"
    description = "Publishes the complete registered fork graph for the requested target platforms"
    repository = "MavenLocal"
    composeProperties = parsedComposeProperties

    requestedRegisteredComponents.forEach {
        publishAvailablePlatformsOnly(rootProject, it)
    }
}

tasks.register("publishComposeJvmToMavenLocal", ComposePublishingTask::class) {
    group = "Compose Multiplatform"
    description = "Publishes only fork-specific Compose Desktop/JVM target modules to Maven Local"
    repository = "MavenLocal"
    composeProperties = parsedComposeProperties

    JetBrainsPublication.jvmComponents.forEach {
        publishAvailablePlatformsOnly(rootProject, it)
    }
}

tasks.register("publishComposeJvmForkRootsToMavenLocal") {
    group = "Compose Multiplatform"
    description = "Publishes KMP roots only for the fork-specific JVM Compose modules"

    JetBrainsPublication.jvmComponents.forEach { component ->
        rootProject.findProject(component.path)
            ?.tasks
            ?.findByName("publishKotlinMultiplatformPublicationToMavenLocal")
            ?.let { dependsOn(it) }
    }
}

tasks.register("publishComposeIosToMavenLocal", ComposePublishingTask::class) {
    group = "Compose Multiplatform"
    description = "Publishes only fork-specific iOS target modules to Maven Local"
    repository = "MavenLocal"
    composeProperties = parsedComposeProperties

    JetBrainsPublication.iosComponents.forEach { component ->
        publishAvailablePlatformsOnly(rootProject, component)
    }
}

tasks.register("publishComposeMacosToMavenLocal", ComposePublishingTask::class) {
    group = "Compose Multiplatform"
    description = "Publishes the complete desktop-native macOS target graph to Maven Local"
    repository = "MavenLocal"
    composeProperties = parsedComposeProperties

    JetBrainsPublication.macosComponents.forEach { component ->
        publishAvailablePlatformsOnly(rootProject, component)
    }
}

tasks.register("publishComposeForkRootsToMavenLocal") {
    group = "Compose Multiplatform"
    description = "Publishes fork KMP roots shared across the release target matrix"

    JetBrainsPublication.nativeComponents
        .filterNot {
            // UI testing depends on the desktop SDL interops. Publish its root with the
            // Linux and Windows targets that ship the fork's ui-test binaries.
            it.path == ":compose:desktop:desktop-native" ||
                it.path == ":compose:components:components-resources" ||
                it.path == ":compose:ui:ui-test"
        }
        .forEach { component ->
            rootProject.findProject(component.path)
                ?.tasks
                ?.findByName("publishKotlinMultiplatformPublicationToMavenLocal")
                ?.let { dependsOn(it) }
        }
}

tasks.register("publishCompleteComposeForkToMavenLocal", ComposePublishingTask::class) {
    group = "Compose Multiplatform"
    description = "Publishes complete fork KMP roots and every requested target to Maven Local"
    repository = "MavenLocal"
    composeProperties = parsedComposeProperties

    JetBrainsPublication.forkComposeComponents.forEach {
        publishAvailablePlatforms(rootProject, it)
    }
}

val libraries = project.findProperty("jetbrains.publication.libraries")
    ?.toString()?.split(",")
    ?: libraryToComponents.keys


tasks.register("testDesktop") {
    group = "Compose Multiplatform"
    dependsOn(allTasksForPublishingProjectsWith(name = "desktopTest"))
    dependsOn(allTasksForPublishingProjectsWith(name = "desktopHeadlessTest"))
}

tasks.register("testWeb") {
    group = "Compose Multiplatform"
    dependsOn(testWebJs)
    dependsOn(testWebWasm)
}

val testWebJs = tasks.register("testWebJs") {
    dependsOn(":compose:foundation:foundation:jsTest")
    dependsOn(":compose:material3:material3:jsTest")
    dependsOn(":compose:ui:ui-text:jsTest")
    dependsOn(":compose:ui:ui:jsTest")
    dependsOn(":compose:ui:ui-test:jsTest")
    dependsOn(":navigation:navigation-runtime:jsTest")
}

val testWebWasm = tasks.register("testWebWasm") {
    // TODO: ideally we want to run all wasm tests that are possible but now we deal only with modules that have skikoTests
    dependsOn(":compose:foundation:foundation:wasmJsTest")
    dependsOn(":compose:material3:material3:wasmJsTest")
    dependsOn(":compose:ui:ui-text:wasmJsTest")
    dependsOn(":compose:ui:ui:wasmJsTest")
    dependsOn(":compose:ui:ui-test:wasmJsTest")
    dependsOn(":navigation:navigation-runtime:wasmJsTest")
}

tasks.register("testIos") {
    group = "Compose Multiplatform"
    val suffix = if (System.getProperty("os.arch") == "aarch64") "SimulatorArm64Test" else "X64Test"
    val iosTestSubtaskName = "ios$suffix"

    dependsOn(":compose:runtime:runtime:$iosTestSubtaskName")
    dependsOn(":compose:ui:ui-text:$iosTestSubtaskName")
    dependsOn(":compose:ui:ui:$iosTestSubtaskName")
    dependsOn(":compose:material3:material3:$iosTestSubtaskName")
    dependsOn(":compose:foundation:foundation:$iosTestSubtaskName")
}

tasks.register("testRuntimeNative") {
    group = "Compose Multiplatform"
    dependsOn(":compose:runtime:runtime:macosX64Test")
}

tasks.register("testComposeModules") { // used in https://github.com/JetBrains/androidx/tree/jb-main/.github/workflows
    group = "Compose Multiplatform"
    // TODO: download robolectrict to run ui:ui:test
    // dependsOn(":compose:ui:ui:test")

    dependsOn(":compose:ui:ui-graphics:test")
    dependsOn(":compose:ui:ui-geometry:test")
    dependsOn(":compose:ui:ui-unit:test")
    dependsOn(":compose:ui:ui-util:test")
    dependsOn(":compose:runtime:runtime:test")
    dependsOn(":compose:runtime:runtime-saveable:test")
    dependsOn(":compose:material:material:test")
    dependsOn(":compose:material:material-ripple:test")
    dependsOn(":compose:foundation:foundation:test")
    dependsOn(":compose:animation:animation:test")
    dependsOn(":compose:animation:animation-core:test")
    dependsOn(":compose:animation:animation-core:test")

    // TODO: enable ui:ui-text:test
    // dependsOn(":compose:ui:ui-text:test")
    // compose/out/androidx/compose/ui/ui-text/build/intermediates/tmp/manifest/test/debug/tempFile1ProcessTestManifest10207049054096217572.xml Error:
    // android:exported needs to be explicitly specified for <activity>. Apps targeting Android 12 and higher are required to specify an explicit value for `android:exported` when the corresponding component has an intent filter defined.
}

tasks.register("jbApiDump") {
    group = "Compose Multiplatform"
    dependsOn(apiValidationTasks(suffix = "ApiDump"))
}

tasks.register("jbApiCheck") {
    group = "Compose Multiplatform"
    dependsOn(apiValidationTasks(suffix = "ApiCheck"))
}

fun apiValidationTasks(suffix: String) = buildSet<Task> {
    fun Iterable<Task>.filterComposePlatforms(vararg platforms: ComposePlatforms) =
        filter { task ->
            val project = task.project
            val component = project.composeComponent
            platforms.any {
                component != null
                    && it in component.supportedPlatforms
            }
        }

    fun Iterable<Task>.filterComposePlatforms(platforms: Set<ComposePlatforms>) =
        filterComposePlatforms(*platforms.toTypedArray())

    this += allTasksForPublishingProjectsWith(name = "desktop$suffix")
        .filterComposePlatforms(ComposePlatforms.Desktop)

    this += allTasksForPublishingProjectsWith(name = "android$suffix")
        .filterComposePlatforms(ComposePlatforms.ANDROID)

    val klibPlatforms = if (System.getProperty("os.name") == "Mac OS X") {
        ComposePlatforms.GENERATE_KLIB
    } else {
        ComposePlatforms.GENERATE_KLIB - ComposePlatforms.DARWIN
    }
    this += allTasksForPublishingProjectsWith(name = "klib$suffix")
        .filterComposePlatforms(klibPlatforms)
}

fun allTasksForPublishingProjectsWith(name: String): List<Task> =
    rootProject.subprojects.mapNotNull { project ->
         if (JetBrainsPublication.shouldPublish(project)) {
             project.tasks.findByName(name)
         } else {
             null
         }
    }
