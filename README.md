# Compose Native

[![Maven Central Version](https://img.shields.io/maven-central/v/dev.brahmkshatriya.compose/compose-gradle-plugin?label=Maven%20Central)](https://central.sonatype.com/artifact/dev.brahmkshatriya.compose/compose-gradle-plugin)

Compose Multiplatform for Linux and Windows Kotlin/Native. It produces native executables with no
JVM requirement and can be added to an existing multiplatform project without replacing official
Compose on unsupported targets.

Supported native targets: Linux x64, Linux arm64, Windows x64, macOS x64, and macOS arm64.

## Installation

The Gradle plugin is published to Maven Central, so add it to plugin resolution in
`settings.gradle.kts`:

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

Replace `VERSION` with the version shown by the Maven Central badge above, then choose how broadly you want to use the fork.

### Native only

Use official Compose in `commonMain` and the fork only in `desktopNativeMain`. Android, JVM, Apple,
JS, and Wasm continue using official Compose.

```kotlin
val composeNativeVersion = "VERSION"

kotlin {
    desktopNative {
        binaries.executable {
            entryPoint = "com.example.main"
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.compose.ui:ui:1.13.0")
            implementation("org.jetbrains.compose.foundation:foundation:1.13.0")
            implementation("org.jetbrains.compose.material3:material3:1.13.0")
        }

        desktopNativeMain.dependencies {
            implementation("dev.brahmkshatriya.compose.ui:ui:$composeNativeVersion")
            implementation("dev.brahmkshatriya.compose.foundation:foundation:$composeNativeVersion")
            implementation("dev.brahmkshatriya.compose.material3:material3:$composeNativeVersion")
            implementation(
                "dev.brahmkshatriya.compose.desktop:desktop-native:$composeNativeVersion"
            )
        }
    }
}
```

This option keeps Android, JVM desktop, Apple, JS, and Wasm on official Compose while overlaying
only the Linux and Windows Kotlin/Native desktop targets.

### Full fork

Put the fork dependencies in `commonMain` to use the modified `foundation` and `material3` on
Android, JVM desktop, JS, Wasm JS, and iOS. On macOS, Linux, and Windows Kotlin/Native, the same
fork version selects the larger native closure required by the native desktop backend.

```kotlin
val composeNativeVersion = "VERSION"

kotlin {
    desktopNative {
        binaries.executable {
            entryPoint = "com.example.main"
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.compose.ui:ui:1.13.0")
            implementation("dev.brahmkshatriya.compose.foundation:foundation:$composeNativeVersion")
            implementation("dev.brahmkshatriya.compose.material3:material3:$composeNativeVersion")
        }

        desktopNativeMain.dependencies {
            implementation(
                "dev.brahmkshatriya.compose.desktop:desktop-native:$composeNativeVersion"
            )
        }
    }
}
```

On Android, JVM desktop, JS, Wasm JS, and iOS, the application opts into this fork only for
`foundation` and `material3`; the remaining Compose, AndroidX, and Skiko dependencies stay on their
official JetBrains/AndroidX coordinates. macOS x64/arm64, Linux x64/arm64, and Windows x64 use the
larger native fork closure and native Skiko required by the desktop-native backend.

The published Apple targets are `iosArm64`, `iosSimulatorArm64`, `macosX64`, and `macosArm64`.
iOS uses official support libraries and Skiko; macOS uses the native fork closure.

To run the JVM component catalogue against the in-tree fork implementation:

```bash
./gradlew :demo:runJvmCatalogue
```

<details>
<summary><strong>Fork-specific Compose changes</strong></summary>

### Foundation: stackable sticky headers

`LazyColumn`, `LazyRow`, and lazy grids add an `isSlidable` argument to `stickyHeader`:

```kotlin
LazyColumn {
    stickyHeader(isSlidable = false) {
        Text("Always pinned")
    }

    stickyHeader(isSlidable = true) {
        Text("Pushed away by the next header")
    }
}
```

`isSlidable = true` keeps the normal sticky-header behavior. With `false`, the header stays pinned
and later sticky headers stack after it. The default is `true`, so existing calls keep their normal
behavior. Sticky-header positioning also accounts for the lazy container's top content padding.

### Material 3: desktop bottom-sheet behavior

The fork adjusts `BottomSheetScaffold` without adding public API:

- nested scrollable content no longer causes an extra sheet bounce;
- mouse-wheel delta is not handed to the sheet when a nested child reaches its scroll boundary;
- mouse dragging does not move/open the sheet, while touch dragging continues to work normally;
- sheet anchor updates and placement no longer apply duplicate visual movement.

### Material 3: Views-aligned loading and circular progress animations

The fork changes the **indeterminate** Material 3 indicators without changing their public APIs:

- `LoadingIndicator` and `ContainedLoadingIndicator` keep the original seven-shape sequence,
  morph spring (`dampingRatio = 0.6f`, `stiffness = 200f`, `visibilityThreshold = 0.1f`), and
  **650 ms** morph interval. Their per-shape 90° rotation runs independently of the morph spring
  over **194 ms**, using `CubicBezierEasing(0.24f, 0f, 0.68f, 0.91f)` so spring settling cannot
  briefly reverse the rotation. The existing **4,666 ms** continuous rotation is retained.
- An independent **500 ms** scale animation gives each morph a controlled bounce, using
  `FastOutSlowInEasing` between these keyframes: `1.0×` at 0 ms, `0.985×` at 75 ms,
  `1.10×` at 175 ms, `0.975×` at 400 ms, and `1.0×` at 500 ms. This replaces an initial
  high-velocity spring impulse with a softer start and measured recoil.
- The indeterminate `CircularProgressIndicator` uses a single **5,400 ms** clock and four
  Views-style advance segments. The head and tail each advance through eased 667 ms phases,
  keeping the circular arc moving forward rather than pulling an edge backwards during a
  transition. Track and indicator arcs share the same playhead.

These changes apply when consuming the fork's `material3` artifact on supported platforms;
official AndroidX and JetBrains Compose artifacts retain their own animation behavior. The
implementation was also compared side-by-side with Material Components **Views 1.14.0** on an
Android device. It follows the same seven shapes and 650 ms morph cadence but is intentionally
not frame-identical because of the fork's rotation and scale timing.

</details>

`desktopNative` creates `linuxX64`, `linuxArm64`, `mingwX64`, `macosX64`, and `macosArm64` plus a shared
`desktopNativeMain` source set. `desktop-native` provides the native window/application APIs and
brings in the native Skiko dependency.

The plugin creates shared `appleMain`, `macosMain`, and `linuxMain` source sets for declared targets.
Linux targets depend on `linuxMain`, which depends on `linuxWindowsMain`. macOS targets depend on
`macosMain`, which depends on both `desktopNativeMain` and `appleMain`; other Apple targets inherit
`appleMain` too. The matching `appleTest`, `macosTest`, and `linuxTest` source sets work the same way.
Each shared folder belongs to one source set, so IDEs can resolve its `expect`/`actual` declarations
without duplicate source roots or per-target `kotlin.srcDir` configuration.

## System requirements

JDK 21 and the Kotlin/Native toolchain are required.

On macOS, the desktop-native backend selects Metal when a system Metal device is available and
falls back to OpenGL otherwise. Set `COMPOSE_MACOS_RENDER_API=AUTO`, `METAL`, or `OPENGL` to
override the selection (`AUTO` is the default). Native OpenGL interop requires the OpenGL renderer.

On Linux, install SDL3, Fontconfig, D-Bus, and OpenGL/EGL development libraries. For example:

```shell
# Arch Linux
sudo pacman -S jdk21-openjdk gcc pkgconf sdl3 fontconfig dbus mesa

# Debian / Ubuntu with SDL3 packages available
sudo apt install openjdk-21-jdk g++ pkg-config libsdl3-dev \
    libfontconfig1-dev libdbus-1-dev libegl-dev libgl-dev
```

Windows x64 builds do not require a separately installed SDL3 SDK. The Gradle plugin downloads the
matching SDL3 bundle for linking and stages SDL3, Skia ICU data, and the MinGW runtime DLLs for
executable run tasks and Windows distributions.

## Published targets

| Target | Fork artifacts |
| --- | --- |
| Linux x64 | Yes |
| Linux arm64 | Yes |
| Windows x64 | Yes |
| Android | Yes |
| JS | Yes |
| Wasm JS | Yes |
| JVM desktop | Yes |
| iOS arm64 | Yes |
| iOS simulator arm64 | Yes |
| macOS arm64 | Yes |
| macOS x64 | Yes |
| Windows arm64 | No |

## Packaging

When an executable is configured, the plugin also uses `src/main/kotlin` as native desktop source
and `src/main/composeResources` as native Compose resources. Linux builds get AppDir/AppImage tasks;
Windows x64 gets a self-contained distribution directory, zip, MSI, and installer EXE tasks.
`desktopNative()` includes macOS x64 and macOS arm64 alongside Linux x64, Linux arm64, and Windows
x64. macOS executable targets inherit the same `desktopNativeMain` sources and get `.app` bundle
and `.dmg` packaging tasks.

Application metadata can be customized with `composeNativeApplication`:

```kotlin
composeNativeApplication {
    applicationName.set("Example")
    packageName.set("com.example.app")
    executableName.set("example")
}
```

Windows x64 packaging creates `packageWindowsX64ReleaseZip`, `packageWindowsX64ReleaseMsi`, and
`packageWindowsX64ReleaseInstallerExe` (with `packageWindowsX64ReleaseInstaller` as an alias for the
EXE installer). The MSI task uses WiX 4+ (`wix`) or WiX 3 (`candle` + `light`); the EXE installer
uses NSIS (`makensis`). The tools are discovered from PATH/common Windows install locations, or can
be configured with `windowsWixExecutable` / `windowsNsisExecutable` or the
`COMPOSE_WINDOWS_WIX` / `COMPOSE_WINDOWS_NSIS` environment variables. Both installers consume the
same staged Windows distribution as the zip, including SDL 3, MinGW runtime DLLs, Skiko ICU data,
Compose resources, and configured `windowsX64RuntimeFiles`. Windows x64 release executables link
with `-Wl,--subsystem,windows` by default so no console window opens; set `windowsConsole.set(true)`
in `composeNativeApplication` to keep a console window.

For macOS, configure the native executable explicitly:

```kotlin
kotlin {
    macosX64 {
        binaries.executable {
            entryPoint = "com.example.main"
        }
    }
    // Or macosArm64 { binaries.executable { ... } }
}
```

This creates `prepareMacosX64ReleaseAppBundle` / `packageMacosX64ReleaseDmg` (or the arm64
equivalents). If only one macOS executable target is present, `prepareMacosReleaseAppBundle` and
`packageReleaseDmg` are also available as aliases. Packaging runs on macOS, copies Compose
resources into `Contents/Resources`, bundles configured runtime dylibs plus SDL 3 when needed,
rewrites their Mach-O load paths into `Contents/Frameworks`, and ad-hoc signs the resulting
`.app`. Use `macosX64RuntimeFiles` or `macosArm64RuntimeFiles` for additional dylibs.
Distribution outside local development still requires normal Developer ID signing and Apple
notarization.

## Versions

| Component | Version |
| --- | --- |
| Compose Native Gradle plugin / fork artifacts | Maven Central badge above |
| JetBrains Compose plugin | `1.14.0-alpha01` |
| Kotlin / Compose compiler | `2.3.20` |
| Native Skiko | `0.158.0-alpha02` |
| Official Skiko (JVM, iOS, JS, Wasm) | `0.158.0` |

## Limitations

- Windows arm64 is not supported.
- Windows accessibility does not yet expose a complete UI Automation provider.
- Transparent windows depend on compositor support.
- Linux arm64 cross-linking from x64 requires an arm64 sysroot with the native dependencies.
- SVG files are not currently supported by the native Compose resource reader.

See [PUBLISHING.md](PUBLISHING.md) for release and publication details.

## License

Compose sources retain their upstream AndroidX and JetBrains licenses. Packaged third-party runtime
components retain their respective licenses.

## Local publication

Run `scripts/publish-linux-native-to-maven-local.sh VERSION` on Linux or
`scripts/publish-macos-to-maven-local.sh VERSION` on macOS. These scripts publish shared desktop
API metadata separately from native binaries. Publishing Linux x64 alone still supplies the window
APIs and SDL bindings to the IDE; other platforms need their own binaries before compilation and
linking can succeed.

The shared metadata step uses two native header targets to commonize CInterop declarations. It
compiles no second platform binary. Subsequent publication steps preserve that API metadata and
add only the platform binaries actually present in the repository.
