# Compose Native publication contract

The fork is published under `dev.brahmkshatriya` without replacing JetBrains Compose coordinates.
Consumers explicitly choose the fork coordinates and versions in their dependency declarations.

## Version set

| Role | Version |
| --- | --- |
| Fork artifacts | release tag (`VERSION`) |
| JetBrains Compose upstream | `1.14.0-alpha01` |
| Maven Central Material 3 upstream | `1.14.0-alpha01` |
| Official Skiko (JVM/web/iOS) | `0.158.0` |
| Native Skiko fork | `0.158.0-alpha02` |
| Kotlin | `2.4.20` |

The release version comes from the Git tag and is passed into every publication job. Repository
defaults use `0.0.0-SNAPSHOT` for development builds, so publishing a new release does not require
a version-bump commit. Upstream compatibility pins live in `gradle.properties`; Material 3 is
pinned separately because it has an independent release train. Keep the Gradle plugin's native
Skiko fallback synchronized with `compose.native.skiko.version`.

Native Skiko `0.158.0-alpha02` is published to Maven Central for all five desktop Native targets.
Official Skiko `0.156.1` currently resolves from JetBrains' development repository,
which this source build already includes. Consumers of locally published Compose artifacts
should include the same repository for official Skiko:

```kotlin
repositories {
    maven("https://packages.jetbrains.team/maven/p/cmp/dev") {
        content { includeGroup("org.jetbrains.skiko") }
    }
}
```

## Linux x64 coordinates

Native Skiko is built as `dev.brahmkshatriya.skiko:skiko:0.156.1`. JVM desktop, iOS, JS, and
Wasm continue to use the official JetBrains Skiko artifacts; Linux, Windows, and macOS native use the
fork. Native platform module metadata is
rewritten during publication so it records that fork coordinate instead of the shared source set's
official Skiko compile coordinate. The Compose target closure is defined once by
`JetBrainsPublication.nativeComponents` and contains:

- lifecycle: `lifecycle-common`, `lifecycle-runtime`, `lifecycle-runtime-compose`,
  `lifecycle-viewmodel`, `lifecycle-viewmodel-compose`, `lifecycle-viewmodel-savedstate`
- saved state and navigation: `savedstate`, `savedstate-compose`, `navigationevent-compose`
- runtime and UI: `runtime`, `runtime-saveable`, `ui`, `ui-backhandler`, `ui-geometry`,
  `ui-graphics`, `ui-skiko`, `ui-text`, `ui-unit`, `ui-util`, and `desktop-native`
- higher layers: `animation`, `animation-core`, `foundation`, `foundation-layout`,
  `animation-graphics`, `material`, `material-ripple`, `material3`, `components-resources`

Each root Gradle module metadata file advertises only the targets actually published under the
fork namespace. `desktop-native` also receives a standard `desktopNativeMain` metadata fragment,
compiled separately from platform binaries and bundled with genuinely commonized SDL and
native-desktop CInterop metadata. The shared Kotlin fragment has no concrete native target;
CInterop manifests retain the header targets actually commonized. Android Studio imports these
fragments as separate KLIB dependencies. Other platforms still require their own native binary
publications before compilation and linking can succeed.

## Local publication

The local scripts default to `0.0.0-SNAPSHOT`. Pass `VERSION` as the first argument when you
want to reproduce the coordinates of a tagged release locally.

Run:

```bash
./scripts/publish-linux-native-to-maven-local.sh
```

The script resolves native Skiko `0.156.1`, publishes the complete Compose target closure through
`:mpp:publishComposeNativeToMavenLocal`, publishes the directly compilable KMP
roots, compiles shared desktop metadata using two header targets, and then merges all locally
published platform variants into aggregate metadata in Maven Local. Existing Android and Web
variants are retained. It also publishes the `dev.brahmkshatriya.compose` Gradle plugin and its
plugin marker.

To publish the forked Compose Android, JS, and Wasm variants, run:

```bash
./scripts/publish-android-web-to-maven-local.sh
```

This publishes only the two fork-specific cross-platform modules, `foundation` and `material3`,
through `:mpp:publishComposeForkPlatformsToMavenLocal`, regenerates their aggregate KMP roots, and
republishes the plugin. Their remaining Compose and AndroidX dependencies stay on official
JetBrains/AndroidX coordinates. Android has no Skiko dependency; JS and Wasm deliberately resolve
the official Skiko `0.156.1` artifacts. Support modules such as `desktop-native` and
`components-resources` are not published for these Android/web targets.

To publish the Compose Desktop/JVM variants, run:

```bash
./scripts/publish-jvm-to-maven-local.sh
```

This publishes only the fork-specific `foundation` and `material3` `desktop` variants,
regenerates their KMP roots, and republishes the consumer plugin. Every other Compose and AndroidX
dependency stays on official JetBrains/AndroidX coordinates. JVM desktop uses official
`org.jetbrains.skiko:skiko:0.156.1`; the larger fork closure and `desktop-native` remain
specific to desktop Kotlin/Native targets.

To publish the iOS device and Apple Silicon simulator variants on macOS, run:

```bash
./scripts/publish-ios-to-maven-local.sh
```

This publishes `iosArm64` and `iosSimulatorArm64` only for the two fork-specific modules,
`foundation` and `material3`, publishes their corresponding KMP roots, and republishes the consumer
plugin. All other Compose and AndroidX dependencies, including `ui-uikit`, resolve from official
JetBrains/AndroidX coordinates. iOS uses the official
`org.jetbrains.skiko:skiko:0.156.1`; the desktop-native Skiko fork is not substituted into
iOS configurations.

To publish the macOS x64 and arm64 variants on macOS, run:

```bash
./scripts/publish-macos-to-maven-local.sh
```

This publishes the complete native fork closure for both `macosX64` and `macosArm64`, synthesizes
coherent KMP roots containing both architectures, and republishes the consumer plugin. macOS follows
the same native-backend policy as Linux and Windows: support Compose/AndroidX modules are resolved to
the fork where required, and Skiko resolves to `dev.brahmkshatriya.skiko:skiko:0.156.1`.

## Consumer plugin

Add Maven Central to plugin resolution in `settings.gradle.kts`:

```kotlin
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
```

Apply the plugin alongside the official Compose plugin:

```kotlin
plugins {
    kotlin("multiplatform") version "2.3.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.20"
    id("org.jetbrains.compose") version "1.13.0"
    id("dev.brahmkshatriya.compose") version "VERSION"
}
```

The official plugin provides resource tasks and application integration. Declare the desired fork
artifacts and versions explicitly:

```kotlin
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(
                "dev.brahmkshatriya.compose.foundation:foundation:VERSION"
            )
            implementation(
                "dev.brahmkshatriya.compose.material3:material3:VERSION"
            )
        }
        desktopNativeMain.dependencies {
            implementation(
                "dev.brahmkshatriya.compose.desktop:desktop-native:VERSION"
            )
        }
    }
}
```

The `composeNativeApplication` extension configures native application linking and packaging;
the plugin does not add Compose dependencies.
Explicit fork dependencies drive scoped substitution: declarations in `desktopNativeMain` enable
the larger Linux/Windows native overlay, while fork declarations in `commonMain` replace only the
selected modules on Android/JVM/web/iOS and expand to the full native closure on macOS. For native
platform publications, generated Gradle metadata is also repaired so stale
`org.jetbrains.skiko:skiko` entries point to the native Skiko fork. This producer-side metadata fix
covers Linux x64, Linux ARM64, MinGW x64, macOS x64, and macOS arm64; it does not change iOS or JVM
Skiko. Desktop Native resolution also aligns stale transitive Skiko versions to `0.156.1`, unless
`desktopNativeMain` explicitly declares another fork version. AndroidX Compose substitutions remain restricted to modules published by the fork, while the
broader Compose/AndroidX substitution set is used only by native-overlay configurations.

The native overlay selector recognizes `linux_x64`, `linux_arm64`, `mingw_x64`, `macos_x64`, and
`macos_arm64`. Their matching native Skiko and Compose artifacts must be published before use. For
the shared `desktopNativeMain` metadata
configuration, the plugin sets the native-target attribute
to `linux_x64` as a representative variant so Gradle can resolve native-only Compose roots that do
not publish a target-independent metadata variant. Concrete Linux ARM64 and MinGW compilations still
resolve their own target variants.

## Maven Central publication

The tag workflow `.github/workflows/publish-compose-native-central.yml` builds and merges:

- Android, JS, and Wasm fork artifacts
- Compose Desktop/JVM fork artifacts
- `foundation` and `material3` iOS arm64 device and arm64 simulator fork artifacts
- complete macOS x64 and macOS arm64 native fork artifacts
- Linux x64, Linux arm64, and Windows x64 native artifacts
- aggregate KMP root metadata
- the Gradle plugin implementation and plugin marker

The `ui-test` root is compiled with Linux, Windows, and JS targets. JS keeps common KMP metadata
available, and the aggregate root links only the platform binaries included in the release.

The workflow signs and uploads the complete set as one automatically released Central Portal deployment.
The workflow finishes after Central accepts the upload; validation and automatic publication then
continue asynchronously in Central Portal. The platform build jobs do not receive publication
secrets; only the final merge job can sign and upload the bundle.

Configure these GitHub Actions repository secrets:

- `GRADLE_PROPERTIES`: the publication properties normally stored in
  `~/.gradle/gradle.properties`, including `mavenCentralUsername`, `mavenCentralPassword`,
  `signing.keyId`, and `signing.password`. A stored `signing.secretKeyRingFile` value is replaced
  with the CI key path.
- `GPG_SECRET_KEY_RING_BASE64`: the base64-encoded secret key ring file.

The Git tag is the release-version authority. Create and push a signed version tag; the workflow
passes that tag version to every fork publication and to the Gradle plugin:

```bash
VERSION=<release-version>
git tag -s "$VERSION" -m "Release $VERSION"
git push origin "$VERSION"
```

The deployment includes both the implementation artifact
`dev.brahmkshatriya.compose:compose-gradle-plugin:VERSION` and the marker
`dev.brahmkshatriya.compose:dev.brahmkshatriya.compose.gradle.plugin:VERSION`.
Native Skiko `0.156.1` is available on Maven Central for this release. Local macOS publication can also resolve the same coordinate from
`MAVEN_LOCAL_REPOSITORY`. Do not reuse a published tag version: Central releases are immutable.
