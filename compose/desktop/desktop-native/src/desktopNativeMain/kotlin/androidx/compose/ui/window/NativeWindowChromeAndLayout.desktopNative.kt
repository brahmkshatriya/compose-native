@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    org.jetbrains.skiko.InternalSkikoApi::class,
)

package androidx.compose.ui.window

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.scene.hasInvalidations
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import cnames.structs.SDL_Window
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import nativedesktop.*
import sdl3.SDL_GetError
import sdl3.SDL_GetWindowDisplayScale
import sdl3.SDL_GetWindowFlags
import sdl3.SDL_GetWindowPosition
import sdl3.SDL_GetWindowSize
import sdl3.SDL_GetWindowSizeInPixels
import sdl3.SDL_HideWindow
import sdl3.SDL_MinimizeWindow
import sdl3.SDL_RestoreWindow
import sdl3.SDL_SetWindowBordered
import sdl3.SDL_SetWindowHitTest
import sdl3.SDL_SetWindowMaximumSize
import sdl3.SDL_SetWindowMinimumSize
import sdl3.SDL_SetWindowPosition
import sdl3.SDL_SetWindowResizable
import sdl3.SDL_SetWindowSize
import sdl3.SDL_ShowWindow
import sdl3.SDL_WINDOW_FULLSCREEN
import sdl3.SDL_WINDOW_MAXIMIZED
import sdl3.SDL_WINDOW_MINIMIZED
import sdl3.SDL_WINDOW_RESIZABLE

/** Receiver scope used by [application], [awaitApplication], and [launchApplication]. */
internal fun NativeWindowHost.render(forceDraw: Boolean = false, advanceComposition: Boolean = false): Boolean {
    if (!isRenderable) return false
    val window = sdlWindow ?: return false
    val nativeLayer = skiaLayer ?: return false
    val nativeScene = scene ?: return false
    if (!rendering.compareAndSet(expect = false, update = true)) {
        if (forceDraw) forcedRenderScheduled.value = true
        renderScheduled.value = true
        application.requestFrame()
        return false
    }
    var presented = false
    try {
        renderScheduled.value = false
        val scheduledForceDraw = forcedRenderScheduled.getAndSet(false)
        val nextMetrics = queryMetrics(window)
        val metricsChanged = nextMetrics != metrics
        if (metricsChanged) {
            applyMetricsUpdate(window, nativeScene, nextMetrics)
        }
        val shouldAdvanceComposition =
            (advanceComposition || (metricsChanged && !application.frameDispatchInProgress)) &&
                application.frameRecomposer.hasPendingWork()
        if (shouldAdvanceComposition) {
            application.performFrame()
            if (
                !isRenderable ||
                    sdlWindow !== window ||
                    skiaLayer !== nativeLayer ||
                    scene !== nativeScene
            ) {
                return false
            }
        }
        platformContext.updateTextInputRect(nextMetrics)
        val hadMainLayout = nativeScene.hasPendingMeasureOrLayout
        val hadChromeLayout = chromeScene?.hasPendingMeasureOrLayout == true
        val hadPendingLayout = hadMainLayout || hadChromeLayout
        val composeNeedsDraw =
            forceDraw ||
                scheduledForceDraw ||
                metricsChanged ||
                hadPendingLayout ||
                nativeScene.hasInvalidations() ||
                chromeScene?.hasInvalidations() == true
        if (composeNeedsDraw) {
            if (hadMainLayout) nativeScene.measureAndLayout()
            if (hadChromeLayout) chromeScene?.measureAndLayout()
            val rendered = nativeLayer.nativeRender(force = true)
            if (
                !rendered &&
                    nativeLayer.nativeRenderApi == org.jetbrains.skiko.GraphicsApi.METAL
            ) {
                forcedRenderScheduled.value = true
                renderScheduled.value = true
                application.requestFrame()
                return false
            }
            presented = rendered
            if (windowShadowRefreshPending) {
                windowShadowRefreshPending = false
                if (isDrawingInsideTitleBar && currentPlacement == WindowPlacement.Floating) {
                    kplatform_window_refresh_shadow(window)
                }
            }
            damageTracker.clear()
            if (renderStats) {
                val total = nextMetrics.pixelWidth * nextMetrics.pixelHeight
                println(
                    "Render [Skia GPU]: $total pixels, CPU upload=0B, " +
                        "layout=$hadPendingLayout resize=$metricsChanged"
                )
            }
        }
        // Accessibility updates are coalesced and performed after the visual frame is
        // presented.
        updateAccessibility(nextMetrics)
        accessibility.refreshAfterLayout()
        if (nativeScene.hasInvalidations() || chromeScene?.hasInvalidations() == true) {
            requestRender()
        }
        return presented
    } finally {
        rendering.value = false
    }
}

internal fun NativeWindowHost.updateAccessibility(currentMetrics: RenderMetrics? = metrics) {
    val resolvedMetrics = currentMetrics ?: return
    val window = sdlWindow ?: return
    memScoped {
        val x = alloc<IntVar>()
        val y = alloc<IntVar>()
        SDL_GetWindowPosition(window, x.ptr, y.ptr)
        accessibility.updateWindow(
            title = currentTitle,
            visible = currentVisible && windowShown && !currentMinimized,
            focused = platformContext.windowInfo.isWindowFocused,
            screenX = x.value + resolvedMetrics.frameInsets.left,
            screenY = y.value + resolvedMetrics.frameInsets.top,
            width = resolvedMetrics.windowWidth,
            height = resolvedMetrics.windowHeight,
            scaleX = resolvedMetrics.inputScaleX,
            scaleY = resolvedMetrics.inputScaleY,
        )
    }
}

internal fun NativeWindowHost.updateWindowInfo(metrics: RenderMetrics) {
    platformContext.windowInfo.containerSize = IntSize(metrics.pixelWidth, metrics.pixelHeight)
    platformContext.windowInfo.containerDpSize =
        DpSize(
            (metrics.pixelWidth / metrics.density).dp,
            (metrics.pixelHeight / metrics.density).dp,
        )
    updateTitleBarInset(metrics.density)
}

internal fun NativeWindowHost.updateTitleBarInset(density: Float = metrics?.density ?: 1f) {
    refreshTitleBarMetrics(density)
    updateTitleBarInsetPx(
        titleBarInsetHeightPx(
            drawingInsideTitleBar = isDrawingInsideTitleBar,
            placement = currentPlacement,
            titleBarHeightPx = resolvedTitleBarHeightPx(density),
        )
    )
}

internal fun NativeWindowHost.refreshTitleBarMetrics(density: Float) {
    val window = sdlWindow ?: return
    if (platformTitleBarMetricsDensity != density) {
        platformTitleBarMetricsDensity = density
        platformCaptionButtonWidthPx = 0
        platformTitleBarHeightPx = 0
    }
    memScoped {
        val captionButtonWidth = alloc<IntVar>()
        val titleBarHeight = alloc<IntVar>()
        if (
            kplatform_window_get_title_bar_metrics(
                window,
                captionButtonWidth.ptr,
                titleBarHeight.ptr,
            ) != 0
        ) {
            if (captionButtonWidth.value > 0) {
                platformCaptionButtonWidthPx = captionButtonWidth.value
            }
            if (titleBarHeight.value > 0) {
                platformTitleBarHeightPx = max(platformTitleBarHeightPx, titleBarHeight.value)
            }
        }
        nativeCaptionButtonsBoundsPx = queryNativeCaptionButtonsBounds(window)
    }
}

internal fun NativeWindowHost.queryNativeCaptionButtonsBounds(window: CPointer<SDL_Window>): Rect? {
    if (
        !isDrawingInsideTitleBar ||
            !usesNativeCaptionButtons(currentTitleBar) ||
            currentPlacement == WindowPlacement.Fullscreen
    ) {
        return null
    }
    return memScoped {
        val buttonsX = alloc<IntVar>()
        val buttonsY = alloc<IntVar>()
        val buttonsWidth = alloc<IntVar>()
        val buttonsHeight = alloc<IntVar>()
        val hasBounds =
            kplatform_window_get_native_caption_buttons_bounds(
                window,
                buttonsX.ptr,
                buttonsY.ptr,
                buttonsWidth.ptr,
                buttonsHeight.ptr,
            ) != 0
        if (!hasBounds || buttonsWidth.value <= 0 || buttonsHeight.value <= 0) return@memScoped null
        Rect(
            left = buttonsX.value.toFloat(),
            top = buttonsY.value.toFloat(),
            right = (buttonsX.value + buttonsWidth.value).toFloat(),
            bottom = (buttonsY.value + buttonsHeight.value).toFloat(),
        )
    }
}

@Composable
internal fun NativeWindowHost.WindowChromeOverlay() {
    if (!isDrawingInsideTitleBar) return
    val topOffsetDp = with(LocalDensity.current) { menuBarHeightPx.toDp() }
    Box(Modifier.fillMaxSize().padding(top = topOffsetDp)) {
        if (state.placement == WindowPlacement.Fullscreen) {
            if (showsClientFullscreenTitleBarReveal(isDrawingInsideTitleBar, currentTitleBar)) {
                scope.FullscreenClientTitleBarReveal(
                    state = state,
                    resizable = currentResizable,
                    titleBar = currentTitleBar,
                    onCloseRequest = closeRequest,
                )
            }
        } else if (PlatformClientTitleBarOutsideFullscreen) {
            scope.ClientTitleBar(
                state = state,
                resizable = currentResizable,
                titleBar = currentTitleBar,
                onCloseRequest = closeRequest,
            )
        }
    }
}

internal fun NativeWindowHost.nativeCaptionButtonExclusions(): NativeCaptionButtonExclusions =
    calculateNativeCaptionButtonExclusions(
        boundsPx = nativeCaptionButtonsBoundsPx,
        windowPixelWidth = metrics?.pixelWidth ?: 0,
        density = metrics?.density ?: 1f,
        fallbackAtStart = PlatformCaptionButtonsAtStart,
    )

internal fun NativeWindowHost.nativeCaptionButtonsLeadingExclusionDp(): Dp =
    (nativeCaptionButtonExclusions().leadingPx / (metrics?.density ?: 1f)).dp

internal fun NativeWindowHost.nativeCaptionButtonsTrailingExclusionDp(): Dp =
    (nativeCaptionButtonExclusions().trailingPx / (metrics?.density ?: 1f)).dp

internal fun NativeWindowHost.resolvedTitleBarHeightPx(density: Float = metrics?.density ?: 1f): Int =
    (if (currentTitleBar is TitleBar.Custom) customTitleBarHeightPx else 0).takeIf { it > 0 }
        ?: platformTitleBarHeightPx.takeIf { it > 0 }
        ?: (NativeTitleBarHeight.value * density).roundToInt()

internal fun NativeWindowHost.titleBarHeightPx(): Int = resolvedTitleBarHeightPx()

internal fun NativeWindowHost.titleBarHeightDp(): Dp = (resolvedTitleBarHeightPx() / (metrics?.density ?: 1f)).dp

internal fun NativeWindowHost.captionButtonWidthDp(): Dp {
    val nativeWidth =
        platformCaptionButtonWidthPx
            .takeIf { it > 0 }
            ?.let { (it / (metrics?.density ?: 1f)).dp }
    return nativeWidth?.takeIf { it > PlatformCaptionButtonWidth } ?: PlatformCaptionButtonWidth
}

internal fun NativeWindowHost.updateTitleBarInsetPx(top: Int) {
    if (top != titleBarInsetPx) {
        titleBarInsetPx = top
        platformContext.updateTitleBarInset(top)
    }
}

internal fun NativeWindowHost.applyMetricsUpdate(
    window: CPointer<SDL_Window>,
    nativeScene: androidx.compose.ui.scene.ComposeScene,
    nextMetrics: RenderMetrics,
) {
    val densityChanged = nextMetrics.density != metrics?.density
    metrics = nextMetrics
    val nextDensity = Density(nextMetrics.density)
    val nextSize = IntSize(nextMetrics.pixelWidth, nextMetrics.pixelHeight)
    nativeScene.density = nextDensity
    nativeScene.size = nextSize
    chromeScene?.density = nextDensity
    chromeScene?.size = nextSize
    clearPointerButtons()
    updateWindowInfo(nextMetrics)
    if (hasTransparentWindowBuffer) {
        kplatform_window_set_transparent(window, 1)
    }
    if (densityChanged) println("$currentTitle: ${nextMetrics.description()}")
}

internal fun NativeWindowHost.queryMetrics(window: CPointer<SDL_Window>): RenderMetrics = memScoped {
    val logicalWidth = alloc<IntVar>()
    val logicalHeight = alloc<IntVar>()
    val surfacePixelWidth = alloc<IntVar>()
    val surfacePixelHeight = alloc<IntVar>()
    val hasLogicalSize = SDL_GetWindowSize(window, logicalWidth.ptr, logicalHeight.ptr)
    SDL_GetWindowSizeInPixels(window, surfacePixelWidth.ptr, surfacePixelHeight.ptr)
    val fallbackDensity = metrics?.density?.takeIf { it > 0f } ?: 1f
    val density = SDL_GetWindowDisplayScale(window).takeIf { it > 0f } ?: fallbackDensity
    val frameInsets = activeClientFrameInsets()
    val frameInsetsPx = frameInsets.scaled(density)
    val resolvedWindowWidth =
        if (hasLogicalSize && logicalWidth.value > 0) {
            frameInsets.contentWidth(logicalWidth.value)
        } else {
            windowWidth.coerceAtLeast(1)
        }
    val resolvedWindowHeight =
        if (hasLogicalSize && logicalHeight.value > 0) {
            frameInsets.contentHeight(logicalHeight.value)
        } else {
            windowHeight.coerceAtLeast(1)
        }
    RenderMetrics(
        windowWidth = resolvedWindowWidth,
        windowHeight = resolvedWindowHeight,
        pixelWidth = frameInsetsPx.contentWidth(surfacePixelWidth.value),
        pixelHeight = frameInsetsPx.contentHeight(surfacePixelHeight.value),
        surfacePixelWidth = surfacePixelWidth.value.coerceAtLeast(1),
        surfacePixelHeight = surfacePixelHeight.value.coerceAtLeast(1),
        frameInsets = frameInsets,
        frameInsetsPx = frameInsetsPx,
        density = density,
    )
}

internal fun NativeWindowHost.activeClientFrameInsets(): ClientFrameInsets =
    clientFrameInsets(isDrawingInsideTitleBar && clientFrameInsetsSupported, currentPlacement)

internal fun NativeWindowHost.applyClientFrameInsets(window: CPointer<SDL_Window>, insets: ClientFrameInsets) {
    kplatform_window_set_frame_insets(
        window,
        insets.left,
        insets.top,
        insets.right,
        insets.bottom,
    )
}

internal fun NativeWindowHost.applyMinimumSize() {
    val window = sdlWindow ?: return
    val insets = configuredClientFrameInsets
    val width =
        if (minimumSize.width.isSpecified) minimumSize.width.value.roundToInt().coerceAtLeast(1)
        else 1
    val height =
        if (minimumSize.height.isSpecified)
            minimumSize.height.value.roundToInt().coerceAtLeast(1)
        else 1
    SDL_SetWindowMinimumSize(window, width + insets.horizontal, height + insets.vertical)
}

internal fun NativeWindowHost.applyMaximumSize() {
    val window = sdlWindow ?: return
    val insets = configuredClientFrameInsets
    val width =
        if (maximumSize.width.isSpecified) {
            maximumSize.width.value.roundToInt().coerceAtLeast(1) + insets.horizontal
        } else 0
    val height =
        if (maximumSize.height.isSpecified) {
            maximumSize.height.value.roundToInt().coerceAtLeast(1) + insets.vertical
        } else {
            0
        }
    SDL_SetWindowMaximumSize(window, width, height)
}

internal fun NativeWindowHost.applyPlacement() {
    val window = sdlWindow ?: return
    val isFullscreen = SDL_GetWindowFlags(window) and SDL_WINDOW_FULLSCREEN != 0uL
    when (currentPlacement) {
        WindowPlacement.Fullscreen -> {
            maximizeRequestPending = false
            placementAfterFullscreenExit = null
            if (!isFullscreen) {
                check(kplatform_window_set_fullscreen(window, 1) != 0) {
                    "Could not enter fullscreen: ${SDL_GetError()?.toKString()}"
                }
            }
        }
        WindowPlacement.Maximized -> {
            maximizeRequestPending = true
            if (isFullscreen) {
                placementAfterFullscreenExit = WindowPlacement.Maximized
                check(kplatform_window_set_fullscreen(window, 0) != 0) {
                    "Could not leave fullscreen before maximizing: ${SDL_GetError()?.toKString()}"
                }
            } else {
                placementAfterFullscreenExit = null
                if (kplatform_window_set_maximized(window, 1) == 0) {
                    maximizeRequestPending = false
                }
            }
        }
        WindowPlacement.Floating -> {
            maximizeRequestPending = false
            if (isFullscreen) {
                placementAfterFullscreenExit = WindowPlacement.Floating
                check(kplatform_window_set_fullscreen(window, 0) != 0) {
                    "Could not leave fullscreen: ${SDL_GetError()?.toKString()}"
                }
            } else {
                placementAfterFullscreenExit = null
                kplatform_window_set_maximized(window, 0)
            }
        }
    }
    syncPlacementUiState(requestRender = false)
}

internal fun NativeWindowHost.applyVisibilityChange(
    window: CPointer<SDL_Window>,
    visible: Boolean,
    requestedMinimized: Boolean,
) {
    if (!visible) {
        if (IsLinuxHost) kplatform_window_set_shadow(window, 0)
        SDL_HideWindow(window)
        currentVisible = false
        windowShown = false
        pendingWaylandPlacement = null
        clearPointerButtons()
        touchPoints.clear()
        return
    }
    if (!requestedMinimized) {
        if (currentMinimized) {
            currentMinimized = false
            state.isMinimized = false
        }
        if (SDL_GetWindowFlags(window) and SDL_WINDOW_MINIMIZED != 0uL) {
            SDL_RestoreWindow(window)
        }
    }
    prepareWindowForShow(window)
    SDL_ShowWindow(window)
    currentVisible = true
    windowShown = true
    if (
        currentPlacement == WindowPlacement.Maximized &&
            SDL_GetWindowFlags(window) and SDL_WINDOW_MAXIMIZED == 0uL
    ) {
        applyPlacement()
    }
    if (waylandDriver && currentIcon != null) {
        applyWindowIcon(window, currentIcon)
    }
    configureHitTest()
    updateTitleBarInset()
    updateWindowShadow()
    windowShadowRefreshPending =
        IsLinuxHost && isDrawingInsideTitleBar && currentPlacement == WindowPlacement.Floating
    if (!requestedMinimized) {
        kplatform_window_activate(window)
    }
    scheduleExposedRender()
}

internal fun NativeWindowHost.prepareWindowForShow(window: CPointer<SDL_Window>) {
    val floatingWidth =
        if (state.size.width.isSpecified) state.size.width.value.roundToInt().coerceAtLeast(1)
        else savedFloatingWidth.coerceAtLeast(1)
    val floatingHeight =
        if (state.size.height.isSpecified) state.size.height.value.roundToInt().coerceAtLeast(1)
        else savedFloatingHeight.coerceAtLeast(1)
    applyClientFrameInsets(window, activeClientFrameInsets())
    if (
        currentPlacement == WindowPlacement.Maximized ||
            currentPlacement == WindowPlacement.Fullscreen
    ) {
        if (waylandDriver) {
            SDL_SetWindowSize(
                window,
                floatingWidth + configuredClientFrameInsets.horizontal,
                floatingHeight + configuredClientFrameInsets.vertical,
            )
        }
        applyPlacement()
        return
    }
    if (!waylandDriver && currentPosition is WindowPosition.Absolute) {
        val pos = currentPosition as WindowPosition.Absolute
        SDL_SetWindowPosition(window, pos.x.value.roundToInt(), pos.y.value.roundToInt())
    }
    val insets = activeClientFrameInsets()
    SDL_SetWindowSize(
        window,
        floatingWidth + insets.horizontal,
        floatingHeight + insets.vertical,
    )
}

internal fun NativeWindowHost.applyMinimizedChange(window: CPointer<SDL_Window>, requestedMinimized: Boolean) {
    currentMinimized = requestedMinimized
    if (requestedMinimized) {
        SDL_MinimizeWindow(window)
        clearPointerButtons()
        touchPoints.clear()
        return
    }
    if (waylandDriver) {
        // Wayland SDL_RestoreWindow calls xdg_toplevel_unset_maximized and cannot unminimize;
        // xdg_activation_v1 unminimizes while preserving maximized state and floating position.
        kplatform_window_activate(window)
    } else {
        SDL_RestoreWindow(window)
        if (currentPlacement == WindowPlacement.Maximized) {
            kplatform_window_set_maximized(window, 1)
        }
        kplatform_window_activate(window)
    }
    scheduleExposedRender()
}

internal fun NativeWindowHost.requestPlacementTransition(nextPlacement: WindowPlacement) {
    val window = sdlWindow ?: return
    val useAsyncWaylandMaximize =
        waylandDriver &&
            currentVisible &&
            windowShown &&
            currentPlacement != WindowPlacement.Fullscreen &&
            nextPlacement != WindowPlacement.Fullscreen &&
            nextPlacement != currentPlacement
    if (useAsyncWaylandMaximize) {
        // Wait for Wayland's configure event before flipping corners, caption icons, and KWin
        // shadow so they commit atomically with the resized frame buffer.
        pendingWaylandPlacement = nextPlacement
        maximizeRequestPending = nextPlacement == WindowPlacement.Maximized
        val accepted =
            kplatform_window_set_maximized(
                window,
                if (nextPlacement == WindowPlacement.Maximized) 1 else 0,
            ) != 0
        if (!accepted) {
            pendingWaylandPlacement = null
            maximizeRequestPending = false
            state.placement = currentPlacement
            consumedPlacementRequest = currentPlacement
        }
        return
    }
    pendingWaylandPlacement = null
    updateCurrentPlacement(nextPlacement)
    state.placement = nextPlacement
    consumedPlacementRequest = nextPlacement
    applyPlacement()
    scheduleExposedRender()
}

internal fun NativeWindowHost.applyExternalPlacement(placement: WindowPlacement, requestRender: Boolean = true) {
    pendingWaylandPlacement = null
    if (placement == WindowPlacement.Fullscreen) {
        updateCurrentPlacement(WindowPlacement.Fullscreen)
    } else {
        currentPlacement = placement
    }
    state.placement = placement
    consumedPlacementRequest = placement
    syncPlacementUiState(requestRender = requestRender)
}

internal fun NativeWindowHost.syncPlacementUiState(requestRender: Boolean = true) {
    sdlWindow?.let { window ->
        applyClientFrameInsets(window, activeClientFrameInsets())
        if (
            IsMacOsHost &&
                isDrawingInsideTitleBar &&
                currentPlacement != WindowPlacement.Fullscreen
        ) {
            kplatform_window_allow_drawing_inside_title_bar(window, 1)
        }
    }
    applyResizable()
    updateTitleBarInset()
    updateWindowShadow()
    if (requestRender) scheduleExposedRender()
}

internal fun NativeWindowHost.syncWindowSizeFromSdl(window: CPointer<SDL_Window>) = memScoped {
    val actualWidth = alloc<IntVar>()
    val actualHeight = alloc<IntVar>()
    if (SDL_GetWindowSize(window, actualWidth.ptr, actualHeight.ptr)) {
        applyContentWindowSize(actualWidth.value, actualHeight.value, onlyIfChanged = true)
    }
}

internal fun NativeWindowHost.applyContentWindowSize(
    surfaceWidth: Int,
    surfaceHeight: Int,
    onlyIfChanged: Boolean = false,
) {
    val insets = activeClientFrameInsets()
    val contentWidth = insets.contentWidth(surfaceWidth)
    val contentHeight = insets.contentHeight(surfaceHeight)
    if (onlyIfChanged && contentWidth == windowWidth && contentHeight == windowHeight) return
    windowWidth = contentWidth
    windowHeight = contentHeight
    if (currentPlacement.persistsFloatingGeometry()) {
        savedFloatingWidth = windowWidth
        savedFloatingHeight = windowHeight
        state.size = DpSize(windowWidth.dp, windowHeight.dp)
    }
}

internal fun NativeWindowHost.updateCurrentPlacement(placement: WindowPlacement) {
    if (placement == WindowPlacement.Fullscreen && currentPlacement != placement) {
        placementBeforeFullscreen = currentPlacement
    }
    currentPlacement = placement
}

internal fun NativeWindowHost.applyResizable() {
    val window = sdlWindow ?: return
    val targetResizable = nativeResizeStyleEnabled(currentResizable, currentPlacement)
    val wasResizable = SDL_GetWindowFlags(window) and SDL_WINDOW_RESIZABLE != 0uL
    SDL_SetWindowResizable(window, targetResizable)
    if (IsMacOsHost && wasResizable != targetResizable && isDrawingInsideTitleBar) {
        // SDL's Cocoa_SetWindowResizable replaces the NSWindow styleMask without preserving
        // NSWindowStyleMaskFullSizeContentView; re-apply the extended title bar immediately.
        kplatform_window_allow_drawing_inside_title_bar(window, 1)
        updateTitleBarInset()
    }
}

internal fun NativeWindowHost.configureHitTest() {
    val window = sdlWindow ?: return
    if (currentUndecorated || isDrawingInsideTitleBar) {
        val reference = checkNotNull(hitTestReference)
        check(SDL_SetWindowHitTest(window, NativeWindowHitTest, reference.asCPointer())) {
            "Window hit testing is unavailable: ${SDL_GetError()?.toKString()}"
        }
    } else {
        SDL_SetWindowHitTest(window, null, null)
    }
}

internal fun NativeWindowHost.applyDrawingInsideTitleBar(resizeWindowForInsetChange: Boolean = true) {
    val window = sdlWindow ?: return
    val wasDrawingInsideTitleBar = isDrawingInsideTitleBar
    val enable = currentTitleBar !is TitleBar.Native && !currentUndecorated
    val showNativeCaptionButtons = enable && usesNativeCaptionButtons(currentTitleBar)
    val requestedInsets =
        if (IsLinuxHost && enable && clientFrameInsetsSupported) {
            ClientFrameInsets(
                NativeResizeBorder,
                NativeResizeBorder,
                NativeResizeBorder,
                NativeResizeBorder,
            )
        } else {
            ClientFrameInsets.Zero
        }
    kplatform_window_set_native_caption_buttons_visible(
        window,
        if (showNativeCaptionButtons) 1 else 0,
    )
    isDrawingInsideTitleBar =
        kplatform_window_allow_drawing_inside_title_bar(window, if (enable) 1 else 0) != 0 &&
            enable
    if (wasDrawingInsideTitleBar && !isDrawingInsideTitleBar) {
        clearPointerButtons()
    }
    configuredClientFrameInsets =
        requestedInsets.takeIf { isDrawingInsideTitleBar } ?: ClientFrameInsets.Zero
    // SDL's X11 border-mode change clears _GTK_FRAME_EXTENTS, so publish the insets only after
    // switching to the client-decorated frame. Reapplying is also harmless on Wayland.
    applyClientFrameInsets(window, configuredClientFrameInsets)
    // Disabling the platform title-bar integration can restore decorations on Linux. Preserve
    // the caller's explicit undecorated setting after the platform hook has been reset.
    if (currentUndecorated) SDL_SetWindowBordered(window, false)
    if (
        resizeWindowForInsetChange &&
            wasDrawingInsideTitleBar != isDrawingInsideTitleBar &&
            currentPlacement.persistsFloatingGeometry()
    ) {
        val insets = activeClientFrameInsets()
        SDL_SetWindowSize(
            window,
            windowWidth + insets.horizontal,
            windowHeight + insets.vertical,
        )
        applyMinimumSize()
        applyMaximumSize()
    }
    updateTitleBarInset()
    updateWindowShadow()
    // On Wayland, switching from server-side to client-side decorations is asynchronous.
    // KWin can apply that change after the shadow installed above and clear its association
    // with the surface. Recreate the shadow after the first client-decorated frame.
    windowShadowRefreshPending =
        IsLinuxHost &&
            !wasDrawingInsideTitleBar &&
            isDrawingInsideTitleBar &&
            currentPlacement == WindowPlacement.Floating
}

internal fun NativeWindowHost.updateWindowShadow() {
    if (!IsLinuxHost) return
    val window = sdlWindow ?: return
    val enabled = isDrawingInsideTitleBar && currentPlacement == WindowPlacement.Floating
    kplatform_window_set_shadow(window, if (enabled) 1 else 0)
}

internal fun NativeWindowHost.applyTitleBarMode() {
    val window = sdlWindow ?: return
    if (IsLinuxHost) return
    if (!isDrawingInsideTitleBar) {
        if (IsMacOsHost) {
            kplatform_window_set_title_bar_color(window, -1, -1, -1, -1, -1, -1)
        }
        return
    }
    val foreground = currentTitleBar.foreground
    if (!foreground.isSpecified) {
        if (IsMacOsHost) {
            kplatform_window_set_title_bar_color(window, -1, -1, -1, -1, -1, -1)
        }
        return
    }
    kplatform_window_set_title_bar_color(
        window,
        -1,
        -1,
        -1,
        foreground.red.channelByte(),
        foreground.green.channelByte(),
        foreground.blue.channelByte(),
    )
}

private fun Float.channelByte(): Int = (coerceIn(0f, 1f) * 255f).roundToInt()

