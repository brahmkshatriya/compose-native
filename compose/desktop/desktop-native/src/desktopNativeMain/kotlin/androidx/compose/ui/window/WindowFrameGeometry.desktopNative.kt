@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    org.jetbrains.skiko.InternalSkikoApi::class,
)

package androidx.compose.ui.window

import androidx.compose.foundation.layout.height
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.native.OsFamily
import kotlin.native.Platform as NativePlatform
import kotlinx.cinterop.plus
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import nativedesktop.*
import sdl3.SDL_GetCurrentVideoDriver

internal val NativeTitleBarHeight = 36.dp
internal val DefaultMacOsCaptionButtonClusterWidth = 78.dp
internal val NativeWindowCornerRadius = 6.dp
internal const val NativeResizeBorder = 6
internal val IsLinuxHost = NativePlatform.osFamily == OsFamily.LINUX
internal val IsMacOsHost = NativePlatform.osFamily == OsFamily.MACOSX
internal val IsWindowsHost = NativePlatform.osFamily == OsFamily.WINDOWS

internal data class ClientFrameInsets(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val horizontal: Int
        get() = left + right

    val vertical: Int
        get() = top + bottom

    fun contentWidth(surfaceWidth: Int): Int = (surfaceWidth - horizontal).coerceAtLeast(1)

    fun contentHeight(surfaceHeight: Int): Int = (surfaceHeight - vertical).coerceAtLeast(1)

    fun contentX(surfaceX: Int): Int = surfaceX - left

    fun contentY(surfaceY: Int): Int = surfaceY - top

    fun scaled(scale: Float): ClientFrameInsets =
        ClientFrameInsets(
            (left * scale).roundToInt(),
            (top * scale).roundToInt(),
            (right * scale).roundToInt(),
            (bottom * scale).roundToInt(),
        )

    companion object {
        val Zero = ClientFrameInsets(0, 0, 0, 0)
    }
}

internal fun titleBarWindowRecreationKey(titleBar: TitleBar): Boolean = titleBar is TitleBar.Native

internal fun clientFrameInsets(
    drawingInsideTitleBar: Boolean,
    placement: WindowPlacement,
): ClientFrameInsets =
    if (drawingInsideTitleBar && placement == WindowPlacement.Floating) {
        ClientFrameInsets(
            NativeResizeBorder,
            NativeResizeBorder,
            NativeResizeBorder,
            NativeResizeBorder,
        )
    } else {
        ClientFrameInsets.Zero
    }

internal fun titleBarInsetHeightPx(
    drawingInsideTitleBar: Boolean,
    placement: WindowPlacement,
    titleBarHeightPx: Int,
): Int =
    if (drawingInsideTitleBar && placement != WindowPlacement.Fullscreen) {
        titleBarHeightPx
    } else {
        0
    }

internal fun WindowPlacement.persistsFloatingGeometry(): Boolean = this == WindowPlacement.Floating

internal fun nativeResizeEnabled(resizable: Boolean, placement: WindowPlacement): Boolean =
    resizable && placement == WindowPlacement.Floating

internal fun nativeResizeStyleEnabled(resizable: Boolean, placement: WindowPlacement): Boolean =
    nativeResizeEnabled(resizable, placement) ||
        (resizable &&
            placement == WindowPlacement.Maximized &&
            PlatformKeepsResizableStyleWhenMaximized) ||
        (resizable &&
            placement == WindowPlacement.Fullscreen &&
            PlatformKeepsResizableStyleInFullscreen)

internal fun placementAfterExitingFullscreen(previous: WindowPlacement): WindowPlacement =
    previous.takeUnless { it == WindowPlacement.Fullscreen } ?: WindowPlacement.Floating

/** Resolves the placement to restore when a window manager exits fullscreen externally. */
internal fun placementAfterExternalFullscreenExit(
    isMaximized: Boolean,
    previous: WindowPlacement,
): WindowPlacement =
    if (isMaximized) WindowPlacement.Maximized else placementAfterExitingFullscreen(previous)

internal fun placementAfterCaptionMaximizeToggle(
    current: WindowPlacement,
    isMaximized: Boolean,
    beforeFullscreen: WindowPlacement,
): WindowPlacement =
    when {
        current == WindowPlacement.Fullscreen -> placementAfterExitingFullscreen(beforeFullscreen)
        current == WindowPlacement.Maximized || isMaximized -> WindowPlacement.Floating
        else -> WindowPlacement.Maximized
    }

internal data class NativeCaptionButtonExclusions(
    val leadingPx: Float,
    val trailingPx: Float,
)

internal fun calculateNativeCaptionButtonExclusions(
    boundsPx: Rect?,
    windowPixelWidth: Int,
    density: Float,
    fallbackAtStart: Boolean,
): NativeCaptionButtonExclusions {
    val safeDensity = density.takeIf { it > 0f } ?: 1f
    if (boundsPx == null || boundsPx.width <= 0f || boundsPx.height <= 0f || windowPixelWidth <= 0) {
        val fallbackPx = DefaultMacOsCaptionButtonClusterWidth.value * safeDensity
        return if (fallbackAtStart) {
            NativeCaptionButtonExclusions(leadingPx = fallbackPx, trailingPx = 0f)
        } else {
            NativeCaptionButtonExclusions(leadingPx = 0f, trailingPx = fallbackPx)
        }
    }
    val minPaddingPx = 8f * safeDensity
    val isAtStart = boundsPx.center.x <= windowPixelWidth / 2f
    return if (isAtStart) {
        val trailingPadding = max(boundsPx.left, minPaddingPx)
        NativeCaptionButtonExclusions(
            leadingPx = (boundsPx.right + trailingPadding).coerceAtMost(windowPixelWidth.toFloat()),
            trailingPx = 0f,
        )
    } else {
        val leadingPadding = max(windowPixelWidth - boundsPx.right, minPaddingPx)
        NativeCaptionButtonExclusions(
            leadingPx = 0f,
            trailingPx =
                (windowPixelWidth - boundsPx.left + leadingPadding).coerceAtMost(
                    windowPixelWidth.toFloat()
                ),
        )
    }
}

internal fun isPointInNativeCaptionButtons(
    point: Offset,
    drawingInsideTitleBar: Boolean,
    usesNativeButtons: Boolean,
    placement: WindowPlacement,
    boundsPx: Rect?,
    density: Float,
): Boolean {
    if (!drawingInsideTitleBar || !usesNativeButtons || placement == WindowPlacement.Fullscreen) {
        return false
    }
    val rect = boundsPx ?: return false
    if (rect.width <= 0f || rect.height <= 0f) return false
    val margin = 4f * density.coerceAtLeast(1f)
    return point.x >= rect.left - margin &&
        point.x <= rect.right + margin &&
        point.y >= rect.top - margin &&
        point.y <= rect.bottom + margin
}

internal fun isInternalResizeBorderHit(
    resizable: Boolean,
    placement: WindowPlacement,
    frameInsets: ClientFrameInsets,
    point: Offset,
    pixelWidth: Int,
    pixelHeight: Int,
    density: Float,
): Boolean {
    if (!resizable || placement != WindowPlacement.Floating || frameInsets != ClientFrameInsets.Zero) {
        return false
    }
    val border = NativeResizeBorder * density
    return point.x < border ||
        point.x >= pixelWidth - border ||
        point.y < border ||
        point.y >= pixelHeight - border
}

internal fun isWaylandVideoDriver(): Boolean =
    IsLinuxHost && SDL_GetCurrentVideoDriver()?.toKString() == "wayland"

/** Describes which application windows are blocked while a [DialogWindow] is visible. */
