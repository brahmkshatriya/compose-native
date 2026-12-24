@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    org.jetbrains.skiko.InternalSkikoApi::class,
)

package androidx.compose.ui.window

import androidx.compose.foundation.layout.height
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.scene.ComposeScenePointer
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import nativedesktop.*
import sdl3.SDL_BUTTON_LEFT
import sdl3.SDL_BUTTON_MIDDLE
import sdl3.SDL_BUTTON_RIGHT
import sdl3.SDL_BUTTON_X1
import sdl3.SDL_BUTTON_X2
import sdl3.SDL_EVENT_DROP_BEGIN
import sdl3.SDL_EVENT_DROP_COMPLETE
import sdl3.SDL_EVENT_DROP_FILE
import sdl3.SDL_EVENT_DROP_TEXT
import sdl3.SDL_EVENT_FINGER_DOWN
import sdl3.SDL_EVENT_FINGER_MOTION
import sdl3.SDL_EVENT_FINGER_UP
import sdl3.SDL_EVENT_KEY_DOWN
import sdl3.SDL_EVENT_KEY_UP
import sdl3.SDL_EVENT_MOUSE_BUTTON_DOWN
import sdl3.SDL_EVENT_MOUSE_BUTTON_UP
import sdl3.SDL_EVENT_MOUSE_MOTION
import sdl3.SDL_EVENT_MOUSE_WHEEL
import sdl3.SDL_EVENT_TEXT_EDITING
import sdl3.SDL_EVENT_TEXT_INPUT
import sdl3.SDL_EVENT_WINDOW_CLOSE_REQUESTED
import sdl3.SDL_EVENT_WINDOW_ENTER_FULLSCREEN
import sdl3.SDL_EVENT_WINDOW_EXPOSED
import sdl3.SDL_EVENT_WINDOW_FOCUS_GAINED
import sdl3.SDL_EVENT_WINDOW_FOCUS_LOST
import sdl3.SDL_EVENT_WINDOW_HIDDEN
import sdl3.SDL_EVENT_WINDOW_LEAVE_FULLSCREEN
import sdl3.SDL_EVENT_WINDOW_MAXIMIZED
import sdl3.SDL_EVENT_WINDOW_MINIMIZED
import sdl3.SDL_EVENT_WINDOW_MOUSE_ENTER
import sdl3.SDL_EVENT_WINDOW_MOUSE_LEAVE
import sdl3.SDL_EVENT_WINDOW_MOVED
import sdl3.SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED
import sdl3.SDL_EVENT_WINDOW_RESIZED
import sdl3.SDL_EVENT_WINDOW_RESTORED
import sdl3.SDL_EVENT_WINDOW_SHOWN
import sdl3.SDL_Event
import sdl3.SDL_GetCurrentDisplayMode
import sdl3.SDL_GetDisplayForPoint
import sdl3.SDL_GetDisplayForWindow
import sdl3.SDL_GetDisplayUsableBounds
import sdl3.SDL_GetGlobalMouseState
import sdl3.SDL_GetModState
import sdl3.SDL_GetMouseState
import sdl3.SDL_GetPerformanceCounter
import sdl3.SDL_GetPerformanceFrequency
import sdl3.SDL_GetPrimaryDisplay
import sdl3.SDL_GetWindowFlags
import sdl3.SDL_GetWindowPosition
import sdl3.SDL_HitTestResult
import sdl3.SDL_MinimizeWindow
import sdl3.SDL_Point
import sdl3.SDL_Rect
import sdl3.SDL_WINDOW_MAXIMIZED

/** Receiver scope used by [application], [awaitApplication], and [launchApplication]. */
internal fun NativeWindowHost.handle(event: SDL_Event) {
    when (event.type) {
        SDL_EVENT_WINDOW_CLOSE_REQUESTED.toUInt() -> requestClose()
        SDL_EVENT_WINDOW_SHOWN.toUInt() -> {
            windowShown = true
            updateLifecycle()
            requestRender()
        }
        SDL_EVENT_WINDOW_EXPOSED.toUInt() -> scheduleExposedRender()
        SDL_EVENT_WINDOW_HIDDEN.toUInt() -> {
            windowShown = false
            clearPointerButtons()
            touchPoints.clear()
            updateLifecycle()
        }
        SDL_EVENT_WINDOW_MAXIMIZED.toUInt() -> {
            maximizeRequestPending = false
            pendingWaylandPlacement = null
            placementAfterFullscreenExit = null
            isMaximized = true
            applyExternalPlacement(WindowPlacement.Maximized)
        }
        SDL_EVENT_WINDOW_MINIMIZED.toUInt() -> {
            currentMinimized = true
            state.isMinimized = true
            updateLifecycle()
        }
        SDL_EVENT_WINDOW_RESTORED.toUInt() -> {
            val windowRemainsMaximized =
                maximizeRequestPending ||
                    pendingWaylandPlacement == WindowPlacement.Maximized ||
                    sdlWindow?.let { SDL_GetWindowFlags(it) and SDL_WINDOW_MAXIMIZED != 0uL } ==
                        true
            isMaximized = windowRemainsMaximized
            currentMinimized = false
            if (!windowRemainsMaximized) {
                pendingWaylandPlacement = null
            }
            if (state.placement != WindowPlacement.Fullscreen && !windowRemainsMaximized) {
                applyExternalPlacement(WindowPlacement.Floating, requestRender = false)
            }
            state.isMinimized = false
            updateLifecycle()
            scheduleExposedRender()
        }
        SDL_EVENT_WINDOW_ENTER_FULLSCREEN.toUInt() -> {
            maximizeRequestPending = false
            pendingWaylandPlacement = null
            placementAfterFullscreenExit = null
            isMaximized = false
            applyExternalPlacement(WindowPlacement.Fullscreen)
        }
        SDL_EVENT_WINDOW_LEAVE_FULLSCREEN.toUInt() -> handleLeaveFullscreen()
        SDL_EVENT_WINDOW_MOVED.toUInt() -> {
            val nextPosition = WindowPosition(event.window.data1.dp, event.window.data2.dp)
            currentPosition = nextPosition
            if (currentPlacement.persistsFloatingGeometry()) state.position = nextPosition
            requestRender()
        }
        SDL_EVENT_WINDOW_FOCUS_GAINED.toUInt() -> {
            if (currentMinimized) {
                currentMinimized = false
                state.isMinimized = false
                forcedRenderScheduled.value = true
            }
            platformContext.windowInfo.isWindowFocused = currentFocusable
            updateLifecycle()
            requestRender()
        }
        SDL_EVENT_WINDOW_FOCUS_LOST.toUInt() -> {
            platformContext.windowInfo.isWindowFocused = false
            updateLifecycle()
            clearPointerButtons()
            touchPoints.clear()
            requestRender()
        }
        SDL_EVENT_WINDOW_MOUSE_ENTER.toUInt() -> {
            refreshPointerPosition()
            platformContext.reapplyPointerIcon()
            pointer(PointerEventType.Enter, pointerX, pointerY)
        }
        SDL_EVENT_WINDOW_MOUSE_LEAVE.toUInt() -> {
            pendingWaylandMove = false
            pointer(PointerEventType.Exit, pointerX, pointerY)
        }
        SDL_EVENT_WINDOW_RESIZED.toUInt() -> {
            applyContentWindowSize(event.window.data1, event.window.data2)
            requestRender()
        }
        SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED.toUInt() -> requestRender()
        SDL_EVENT_KEY_DOWN.toUInt(),
        SDL_EVENT_KEY_UP.toUInt() -> {
            if (!currentEnabled || !currentFocusable) return
            key(
                key = composeKeyForSdlScancode(event.key.scancode.toInt()),
                type =
                    if (event.type == SDL_EVENT_KEY_DOWN.toUInt()) {
                        KeyEventType.KeyDown
                    } else {
                        KeyEventType.KeyUp
                    },
                modifiers = event.key.mod.toInt(),
            )
        }
        SDL_EVENT_TEXT_INPUT.toUInt() ->
            if (currentEnabled && currentFocusable) {
                textInput(event.text.text?.toKString().orEmpty())
            }
        SDL_EVENT_TEXT_EDITING.toUInt() ->
            if (currentEnabled && currentFocusable) {
                platformContext.updateComposingText(event.edit.text?.toKString().orEmpty())
            }
        SDL_EVENT_MOUSE_MOTION.toUInt() -> {
            platformContext.nativeDragAndDropManager.pointerMotion()
            if (!currentEnabled) return
            if (event.motion.which == UInt.MAX_VALUE) return
            pointerX = event.motion.x.roundToInt()
            pointerY = event.motion.y.roundToInt()
            if (handleWaylandTitleBarMotion(pointerX, pointerY)) return
            pointer(PointerEventType.Move, pointerX, pointerY)
            if (dropAccepted) scene?.rootDragAndDropNode?.onMoved(currentDropEvent())
        }
        SDL_EVENT_MOUSE_WHEEL.toUInt() -> {
            if (!currentEnabled) return
            pointerX = event.wheel.mouse_x.roundToInt()
            pointerY = event.wheel.mouse_y.roundToInt()
            val direction =
                if (
                    event.wheel.direction == sdl3.SDL_MouseWheelDirection.SDL_MOUSEWHEEL_FLIPPED
                ) {
                    1f
                } else {
                    -1f
                }
            val step = 40f * (metrics?.density ?: 1f)
            val modifiers = SDL_GetModState().toInt()
            val scrollDelta =
                nativeMouseWheelScrollDelta(
                    x = event.wheel.x * step * direction,
                    y = event.wheel.y * step * direction,
                    isShiftPressed = modifiers and SdlShiftMask != 0,
                )
            pointer(PointerEventType.Scroll, pointerX, pointerY, scrollDelta = scrollDelta)
        }
        SDL_EVENT_MOUSE_BUTTON_DOWN.toUInt(),
        SDL_EVENT_MOUSE_BUTTON_UP.toUInt() -> {
            if (!currentEnabled) return
            if (event.button.which == UInt.MAX_VALUE) return
            pointerX = event.button.x.roundToInt()
            pointerY = event.button.y.roundToInt()
            val button = pointerButton(event.button.button) ?: return
            val isDown = event.type == SDL_EVENT_MOUSE_BUTTON_DOWN.toUInt()
            if (button == PointerButton.Primary && handleWaylandTitleBarButton(isDown, pointerX, pointerY)) {
                return
            }
            setButtonPressed(button, isDown)
            pointer(
                if (isDown) PointerEventType.Press else PointerEventType.Release,
                pointerX,
                pointerY,
                button = button,
            )
            if (!isDown && button == PointerButton.Primary) {
                platformContext.nativeDragAndDropManager.pointerRelease()
            }
        }
        SDL_EVENT_FINGER_DOWN.toUInt(),
        SDL_EVENT_FINGER_MOTION.toUInt(),
        SDL_EVENT_FINGER_UP.toUInt() -> {
            if (!currentEnabled) return
            touch(event)
        }
        SDL_EVENT_DROP_BEGIN.toUInt() -> beginDrop()
        SDL_EVENT_DROP_FILE.toUInt() -> receiveDropItem(event, isFile = true)
        SDL_EVENT_DROP_TEXT.toUInt() -> receiveDropItem(event, isFile = false)
        SDL_EVENT_DROP_COMPLETE.toUInt() -> completeDrop()
    }
}

internal fun NativeWindowHost.requestClose() = closeRequest()

internal fun NativeWindowHost.minimize() {
    val window = sdlWindow ?: return
    if (!SDL_MinimizeWindow(window)) return
    // Wayland xdg_toplevel does not emit a minimized event back to the client.
    if (waylandDriver && !currentMinimized) {
        currentMinimized = true
        state.isMinimized = true
        clearPointerButtons()
        touchPoints.clear()
        updateLifecycle()
    }
}

internal fun NativeWindowHost.toggleMaximized() {
    val nextPlacement =
        placementAfterCaptionMaximizeToggle(
            current = currentPlacement,
            isMaximized = isMaximized,
            beforeFullscreen = placementBeforeFullscreen,
        )
    if (nextPlacement == WindowPlacement.Maximized && !currentResizable) return
    requestPlacementTransition(nextPlacement)
}

internal fun NativeWindowHost.requestFocus(): Boolean {
    val window = sdlWindow ?: return false
    if (
        !currentVisible ||
            !windowShown ||
            currentMinimized ||
            !currentEnabled ||
            !currentFocusable
    ) {
        return false
    }
    if (platformContext.windowInfo.isWindowFocused) return true
    return kplatform_window_activate(window) != 0
}

internal fun NativeWindowHost.contentScreenOriginInPixels(): Offset? {
    val window = sdlWindow ?: return null
    val currentMetrics = metrics ?: return null
    if (!currentVisible || !windowShown || currentMinimized) return null
    return memScoped {
        val x = alloc<IntVar>()
        val y = alloc<IntVar>()
        if (!SDL_GetWindowPosition(window, x.ptr, y.ptr)) return@memScoped null
        calculateContentScreenOriginInPixels(
            windowX = x.value,
            windowY = y.value,
            frameInsets = currentMetrics.frameInsets,
            inputScaleX = currentMetrics.inputScaleX,
            inputScaleY = currentMetrics.inputScaleY,
        )
    }
}

internal fun NativeWindowHost.displayRefreshRate(): Float {
    val window = sdlWindow ?: return 60f
    val display = SDL_GetDisplayForWindow(window)
    if (display == 0u) return 60f
    val mode = SDL_GetCurrentDisplayMode(display) ?: return 60f
    return mode.pointed.refresh_rate.takeIf { it.isFinite() && it > 0f } ?: 60f
}

internal fun NativeWindowHost.calculateDefaultWindowSize(displayWidth: Int, displayHeight: Int): Pair<Int, Int> {
    val targetW =
        if (displayWidth <= 800) {
            (displayWidth * 0.85f).roundToInt()
        } else {
            (displayWidth * 0.75f).roundToInt().coerceIn(800, 1280)
        }
    val targetH =
        if (displayHeight <= 600) {
            (displayHeight * 0.85f).roundToInt()
        } else {
            (displayHeight * 0.75f).roundToInt().coerceIn(600, 800)
        }
    return Pair(max(1, targetW), max(1, targetH))
}

internal fun NativeWindowHost.defaultPlatformWindowSize(): Pair<Int, Int> = memScoped {
    val mouseX = alloc<FloatVar>()
    val mouseY = alloc<FloatVar>()
    SDL_GetGlobalMouseState(mouseX.ptr, mouseY.ptr)
    val mousePoint = alloc<SDL_Point>()
    mousePoint.x = mouseX.value.roundToInt()
    mousePoint.y = mouseY.value.roundToInt()
    val mouseDisplay = SDL_GetDisplayForPoint(mousePoint.ptr)
    val display = if (mouseDisplay != 0u) mouseDisplay else SDL_GetPrimaryDisplay()
    if (display != 0u) {
        val usableBounds = alloc<SDL_Rect>()
        if (SDL_GetDisplayUsableBounds(display, usableBounds.ptr)) {
            val w = usableBounds.w
            val h = usableBounds.h
            if (w > 0 && h > 0) return@memScoped calculateDefaultWindowSize(w, h)
        }
        val mode = SDL_GetCurrentDisplayMode(display)
        if (mode != null) {
            val w = mode.pointed.w
            val h = mode.pointed.h
            if (w > 0 && h > 0) return@memScoped calculateDefaultWindowSize(w, h)
        }
    }
    Pair(800, 600)
}

internal fun NativeWindowHost.updateDraggableArea(key: Any, bounds: Rect) {
    draggableAreas[key] = bounds
}

internal fun NativeWindowHost.removeDraggableArea(key: Any) {
    draggableAreas.remove(key)
}

internal fun NativeWindowHost.updateCaptionButtonBounds(type: CaptionButtonType, bounds: Rect?) {
    val window = sdlWindow ?: return
    val nativeType =
        when (type) {
            CaptionButtonType.Minimize -> 0
            CaptionButtonType.Maximize,
            CaptionButtonType.Restore -> 1
            CaptionButtonType.Close -> 2
        }
    if (bounds == null) {
        captionButtonBounds.remove(nativeType)
        updateMeasuredCaptionButtonHeight(nativeType, 0)
        kplatform_window_set_caption_button_bounds(window, nativeType, 0, 0, 0, 0, 0)
        return
    }
    captionButtonBounds[nativeType] = bounds
    val left = floor(bounds.left).toInt()
    val top = floor(bounds.top).toInt()
    val right = ceil(bounds.right).toInt()
    val bottom = ceil(bounds.bottom).toInt()
    updateMeasuredCaptionButtonHeight(nativeType, bottom - top)
    kplatform_window_set_caption_button_bounds(
        window,
        nativeType,
        1,
        left,
        top,
        right - left,
        bottom - top,
    )
}

private fun NativeWindowHost.updateMeasuredCaptionButtonHeight(buttonType: Int, height: Int) {
    if (measuredCaptionButtonHeightsPx[buttonType] == height) return
    measuredCaptionButtonHeightsPx[buttonType] = height
    val measuredHeight = measuredCaptionButtonHeightsPx.maxOrNull() ?: 0
    if (customTitleBarHeightPx != measuredHeight) {
        customTitleBarHeightPx = measuredHeight
        if (currentTitleBar is TitleBar.Custom) updateTitleBarInset()
    }
}

internal fun NativeWindowHost.hitTest(x: Int, y: Int): SDL_HitTestResult {
    // SDL's Wayland backend runs the window hit test again for button-up events. If a
    // Compose-owned drag crosses a resize border, SDL can interpret the release as a native
    // resize action and swallow it. Native move/resize presses are decided before Compose
    // receives button-down, so keep the result normal only while Compose owns the press.
    if (
        primaryPressed || secondaryPressed || tertiaryPressed || backPressed || forwardPressed
    ) {
        return SDL_HitTestResult.SDL_HITTEST_NORMAL
    }
    val currentMetrics = metrics ?: return SDL_HitTestResult.SDL_HITTEST_NORMAL
    val point = currentMetrics.contentPoint(x, y)
    if (
        isPointInNativeCaptionButtons(
            point = point,
            drawingInsideTitleBar = isDrawingInsideTitleBar,
            usesNativeButtons = usesNativeCaptionButtons(currentTitleBar),
            placement = currentPlacement,
            boundsPx = nativeCaptionButtonsBoundsPx,
            density = currentMetrics.density,
        )
    ) {
        return SDL_HitTestResult.SDL_HITTEST_NORMAL
    }
    // Maximized and fullscreen windows fill the workspace and are resized by the window
    // manager, so they never offer resize edges (or the resize cursor that SDL derives
    // from them). Only floating windows expose resize borders.
    if (currentResizable && currentPlacement == WindowPlacement.Floating) {
        val frameInsets = currentMetrics.frameInsets
        val hasExternalFrame = frameInsets != ClientFrameInsets.Zero
        val border = NativeResizeBorder * currentMetrics.density
        val left = if (hasExternalFrame) x < frameInsets.left else point.x < border
        val right =
            if (hasExternalFrame) {
                x >= frameInsets.left + currentMetrics.windowWidth
            } else {
                point.x >= currentMetrics.pixelWidth - border
            }
        val top = if (hasExternalFrame) y < frameInsets.top else point.y < border
        val bottom =
            if (hasExternalFrame) {
                y >= frameInsets.top + currentMetrics.windowHeight
            } else {
                point.y >= currentMetrics.pixelHeight - border
            }
        if (left && top) return SDL_HitTestResult.SDL_HITTEST_RESIZE_TOPLEFT
        if (right && top) return SDL_HitTestResult.SDL_HITTEST_RESIZE_TOPRIGHT
        if (left && bottom) return SDL_HitTestResult.SDL_HITTEST_RESIZE_BOTTOMLEFT
        if (right && bottom) return SDL_HitTestResult.SDL_HITTEST_RESIZE_BOTTOMRIGHT
        if (left) return SDL_HitTestResult.SDL_HITTEST_RESIZE_LEFT
        if (right) return SDL_HitTestResult.SDL_HITTEST_RESIZE_RIGHT
        if (top) return SDL_HitTestResult.SDL_HITTEST_RESIZE_TOP
        if (bottom) return SDL_HitTestResult.SDL_HITTEST_RESIZE_BOTTOM
    }
    if (captionButtonBounds.values.any { it.contains(point) }) {
        return SDL_HitTestResult.SDL_HITTEST_NORMAL
    }
    if (!draggableAreas.values.any { it.contains(point) }) {
        return SDL_HitTestResult.SDL_HITTEST_NORMAL
    }
    // On Wayland, SDL_HITTEST_DRAGGABLE starts xdg_toplevel_move immediately on press and
    // swallows double-clicks. Handle drag threshold + double-click in handle() instead when
    // xdg_toplevel_move is available.
    val deferToWaylandInteractiveMove =
        waylandDriver &&
            sdlWindow?.let { kplatform_window_supports_interactive_move(it) != 0 } == true
    return if (deferToWaylandInteractiveMove) {
        SDL_HitTestResult.SDL_HITTEST_NORMAL
    } else {
        SDL_HitTestResult.SDL_HITTEST_DRAGGABLE
    }
}

private fun NativeWindowHost.pointer(
    type: PointerEventType,
    x: Int,
    y: Int,
    button: PointerButton? = null,
    scrollDelta: Offset = Offset.Zero,
) {
    val currentMetrics = metrics ?: return
    val position = currentMetrics.contentPoint(x, y)
    val buttons = pointerButtons()
    val modifiers = platformContext.windowInfo.keyboardModifiers
    val overlayScene = chromeScene
    if (overlayScene == null || type == PointerEventType.Scroll) {
        scene?.sendPointerEvent(
            eventType = type,
            position = position,
            scrollDelta = scrollDelta,
            buttons = buttons,
            keyboardModifiers = modifiers,
            button = button,
        )
        return
    }

    val inInternalResizeBorder =
        isInternalResizeBorderHit(
            resizable = currentResizable,
            placement = currentPlacement,
            frameInsets = currentMetrics.frameInsets,
            point = position,
            pixelWidth = currentMetrics.pixelWidth,
            pixelHeight = currentMetrics.pixelHeight,
            density = currentMetrics.density,
        )
    val overCaptionButton =
        !inInternalResizeBorder && captionButtonBounds.values.any { it.contains(position) }
    val inFullscreenReveal =
        showsClientFullscreenTitleBarReveal(isDrawingInsideTitleBar, currentTitleBar) &&
            currentPlacement == WindowPlacement.Fullscreen &&
            position.y <= (resolvedTitleBarHeightPx(currentMetrics.density) + 16f * currentMetrics.density)
    val overChrome = overCaptionButton || inFullscreenReveal

    when (type) {
        PointerEventType.Exit -> {
            if (chromeHovered) {
                overlayScene.sendPointerEvent(
                    eventType = PointerEventType.Exit,
                    position = position,
                    scrollDelta = scrollDelta,
                    buttons = buttons,
                    keyboardModifiers = modifiers,
                    button = button,
                )
                chromeHovered = false
            }
            scene?.sendPointerEvent(
                eventType = PointerEventType.Exit,
                position = position,
                scrollDelta = scrollDelta,
                buttons = buttons,
                keyboardModifiers = modifiers,
                button = button,
            )
        }
        PointerEventType.Press -> {
            if (overCaptionButton) {
                chromePointerCaptured = true
                overlayScene.sendPointerEvent(
                    eventType = type,
                    position = position,
                    scrollDelta = scrollDelta,
                    buttons = buttons,
                    keyboardModifiers = modifiers,
                    button = button,
                )
            } else {
                scene?.sendPointerEvent(
                    eventType = type,
                    position = position,
                    scrollDelta = scrollDelta,
                    buttons = buttons,
                    keyboardModifiers = modifiers,
                    button = button,
                )
            }
        }
        PointerEventType.Release -> {
            if (chromePointerCaptured) {
                overlayScene.sendPointerEvent(
                    eventType = type,
                    position = position,
                    scrollDelta = scrollDelta,
                    buttons = buttons,
                    keyboardModifiers = modifiers,
                    button = button,
                )
                if (!primaryPressed && !secondaryPressed && !tertiaryPressed && !backPressed && !forwardPressed) {
                    chromePointerCaptured = false
                }
            } else {
                scene?.sendPointerEvent(
                    eventType = type,
                    position = position,
                    scrollDelta = scrollDelta,
                    buttons = buttons,
                    keyboardModifiers = modifiers,
                    button = button,
                )
            }
        }
        else -> {
            if (chromePointerCaptured) {
                overlayScene.sendPointerEvent(
                    eventType = type,
                    position = position,
                    scrollDelta = scrollDelta,
                    buttons = buttons,
                    keyboardModifiers = modifiers,
                    button = button,
                )
            } else {
                if (overChrome) {
                    val chromeEvent = if (!chromeHovered) PointerEventType.Enter else type
                    chromeHovered = true
                    overlayScene.sendPointerEvent(
                        eventType = chromeEvent,
                        position = position,
                        scrollDelta = scrollDelta,
                        buttons = buttons,
                        keyboardModifiers = modifiers,
                        button = button,
                    )
                } else if (chromeHovered) {
                    chromeHovered = false
                    overlayScene.sendPointerEvent(
                        eventType = PointerEventType.Exit,
                        position = position,
                        scrollDelta = scrollDelta,
                        buttons = buttons,
                        keyboardModifiers = modifiers,
                        button = button,
                    )
                }
                scene?.sendPointerEvent(
                    eventType = if (overCaptionButton) PointerEventType.Exit else type,
                    position = position,
                    scrollDelta = scrollDelta,
                    buttons = buttons,
                    keyboardModifiers = modifiers,
                    button = button,
                )
            }
        }
    }
}

private fun NativeWindowHost.handleLeaveFullscreen() {
    when (placementAfterFullscreenExit) {
        WindowPlacement.Maximized -> {
            placementAfterFullscreenExit = null
            val maximizeAccepted =
                sdlWindow?.let { kplatform_window_set_maximized(it, 1) != 0 } == true
            if (!maximizeAccepted) {
                maximizeRequestPending = false
                pendingWaylandPlacement = null
                applyExternalPlacement(WindowPlacement.Floating)
            } else if (!waylandDriver) {
                syncPlacementUiState()
            }
        }
        WindowPlacement.Floating -> {
            placementAfterFullscreenExit = null
            pendingWaylandPlacement = null
            sdlWindow?.let { kplatform_window_set_maximized(it, 0) }
            syncPlacementUiState()
        }
        else -> {
            pendingWaylandPlacement = null
            val windowIsMaximized =
                sdlWindow?.let { SDL_GetWindowFlags(it) and SDL_WINDOW_MAXIMIZED != 0uL } == true
            isMaximized = windowIsMaximized
            applyExternalPlacement(
                placementAfterExternalFullscreenExit(
                    isMaximized = windowIsMaximized,
                    previous = placementBeforeFullscreen,
                )
            )
        }
    }
}

private fun NativeWindowHost.pointerButtons() =
    PointerButtons(
        isPrimaryPressed = primaryPressed,
        isSecondaryPressed = secondaryPressed,
        isTertiaryPressed = tertiaryPressed,
        isBackPressed = backPressed,
        isForwardPressed = forwardPressed,
    )

private fun pointerButton(button: UByte): PointerButton? =
    when (button) {
        SDL_BUTTON_LEFT.toUByte() -> PointerButton.Primary
        SDL_BUTTON_RIGHT.toUByte() -> PointerButton.Secondary
        SDL_BUTTON_MIDDLE.toUByte() -> PointerButton.Tertiary
        SDL_BUTTON_X1.toUByte() -> PointerButton.Back
        SDL_BUTTON_X2.toUByte() -> PointerButton.Forward
        else -> null
    }

private fun NativeWindowHost.setButtonPressed(button: PointerButton, pressed: Boolean) {
    when (button) {
        PointerButton.Primary -> primaryPressed = pressed
        PointerButton.Secondary -> secondaryPressed = pressed
        PointerButton.Tertiary -> tertiaryPressed = pressed
        PointerButton.Back -> backPressed = pressed
        PointerButton.Forward -> forwardPressed = pressed
    }
}

internal fun NativeWindowHost.clearPointerButtons() {
    primaryPressed = false
    secondaryPressed = false
    tertiaryPressed = false
    backPressed = false
    forwardPressed = false
    pendingWaylandMove = false
    ignoreNextPrimaryRelease = false
    chromePointerCaptured = false
    chromeHovered = false
    chromeScene?.cancelPointerInput()
    scene?.cancelPointerInput()
}

internal fun NativeWindowHost.refreshPointerPosition() {
    memScoped {
        val x = alloc<FloatVar>()
        val y = alloc<FloatVar>()
        SDL_GetMouseState(x.ptr, y.ptr)
        pointerX = x.value.roundToInt()
        pointerY = y.value.roundToInt()
    }
}

private fun NativeWindowHost.handleWaylandTitleBarButton(isDown: Boolean, x: Int, y: Int): Boolean {
    if (!waylandDriver) return false
    if (!isDown) {
        if (pendingWaylandMove) {
            pendingWaylandMove = false
            return true
        }
        if (ignoreNextPrimaryRelease) {
            ignoreNextPrimaryRelease = false
            return true
        }
        return false
    }
    val window = sdlWindow ?: return false
    val currentMetrics = metrics ?: return false
    if (!isDrawingInsideTitleBar && !currentUndecorated) return false
    val point = currentMetrics.contentPoint(x, y)
    val inInternalBorder =
        isInternalResizeBorderHit(
            resizable = currentResizable,
            placement = currentPlacement,
            frameInsets = currentMetrics.frameInsets,
            point = point,
            pixelWidth = currentMetrics.pixelWidth,
            pixelHeight = currentMetrics.pixelHeight,
            density = currentMetrics.density,
        )
    if (inInternalBorder || captionButtonBounds.values.any { it.contains(point) }) return false
    if (!draggableAreas.values.any { it.contains(point) }) return false
    if (kplatform_window_supports_interactive_move(window) == 0) return false

    val now = SDL_GetPerformanceCounter()
    val freq = SDL_GetPerformanceFrequency().coerceAtLeast(1uL)
    val elapsedMillis =
        if (lastTitleBarClickCounter == 0uL || now < lastTitleBarClickCounter) {
            Long.MAX_VALUE
        } else {
            ((now - lastTitleBarClickCounter) * 1_000uL / freq).toLong()
        }
    val isDoubleClick =
        elapsedMillis <= 400L &&
            abs(x - lastTitleBarClickX) <= 8 &&
            abs(y - lastTitleBarClickY) <= 8
    if (isDoubleClick && currentResizable) {
        lastTitleBarClickCounter = 0uL
        pendingWaylandMove = false
        ignoreNextPrimaryRelease = true
        toggleMaximized()
        return true
    }
    pendingWaylandMove = true
    pendingMoveStartX = x
    pendingMoveStartY = y
    lastTitleBarClickCounter = now
    lastTitleBarClickX = x
    lastTitleBarClickY = y
    return true
}

private fun NativeWindowHost.handleWaylandTitleBarMotion(x: Int, y: Int): Boolean {
    if (!pendingWaylandMove) return false
    if (abs(x - pendingMoveStartX) >= 4 || abs(y - pendingMoveStartY) >= 4) {
        pendingWaylandMove = false
        lastTitleBarClickCounter = 0uL
        sdlWindow?.let(::kplatform_window_begin_move)
    }
    return true
}

private fun NativeWindowHost.touch(event: SDL_Event) {
    val currentMetrics = metrics ?: return
    val id = event.tfinger.fingerID.toLong()
    val released = event.type == SDL_EVENT_FINGER_UP.toUInt()
    touchPoints[id] =
        NativeWindowHost.TouchPoint(
            position =
                Offset(
                    event.tfinger.x * currentMetrics.surfacePixelWidth -
                        currentMetrics.frameInsetsPx.left,
                    event.tfinger.y * currentMetrics.surfacePixelHeight -
                        currentMetrics.frameInsetsPx.top,
                ),
            pressure = event.tfinger.pressure,
            pressed = !released,
        )
    val type =
        when (event.type) {
            SDL_EVENT_FINGER_DOWN.toUInt() -> PointerEventType.Press
            SDL_EVENT_FINGER_UP.toUInt() -> PointerEventType.Release
            else -> PointerEventType.Move
        }
    scene?.sendPointerEvent(
        eventType = type,
        pointers =
            touchPoints.map { (pointerId, point) ->
                ComposeScenePointer(
                    id = PointerId(pointerId),
                    position = point.position,
                    pressed = point.pressed,
                    type = PointerType.Touch,
                    pressure = point.pressure,
                )
            },
        keyboardModifiers = platformContext.windowInfo.keyboardModifiers,
        timeMillis = (event.tfinger.timestamp / 1_000_000uL).toLong(),
    )
    if (released) touchPoints.remove(id)
}

private fun NativeWindowHost.beginDrop() {
    if (dropAccepted) {
        val dragEvent = currentDropEvent()
        scene?.rootDragAndDropNode?.onExited(dragEvent)
        scene?.rootDragAndDropNode?.onEnded(dragEvent)
    }
    clearDrop()
    updateDropPointerPosition()
    startDropIfAccepted()
}

private fun NativeWindowHost.receiveDropItem(event: SDL_Event, isFile: Boolean) {
    val nativeData = event.drop.data ?: return
    val value = nativeData.toKString()
    if (isFile) droppedFiles += value else droppedText = value
    updateDropPointerPosition()
    startDropIfAccepted()
}

private fun NativeWindowHost.completeDrop() {
    if (dropAccepted) {
        val dragEvent = currentDropEvent()
        scene?.rootDragAndDropNode?.onDrop(dragEvent)
        scene?.rootDragAndDropNode?.onEnded(dragEvent)
    }
    clearDrop()
}

private fun NativeWindowHost.startDropIfAccepted() {
    if (dropAccepted) return
    val root = scene?.rootDragAndDropNode ?: return
    val dragEvent = currentDropEvent()
    dropAccepted = root.acceptDragAndDropTransfer(dragEvent)
    if (dropAccepted) {
        root.onStarted(dragEvent)
        root.onEntered(dragEvent)
        root.onMoved(dragEvent)
    }
}

private fun NativeWindowHost.updateDropPointerPosition() {
    memScoped {
        val x = alloc<FloatVar>()
        val y = alloc<FloatVar>()
        SDL_GetMouseState(x.ptr, y.ptr)
        pointerX = x.value.roundToInt()
        pointerY = y.value.roundToInt()
    }
}

private fun NativeWindowHost.clearDrop() {
    droppedFiles.clear()
    droppedText = null
    dropAccepted = false
}

private fun NativeWindowHost.currentDropEvent(): DragAndDropEvent {
    val currentMetrics = metrics
    val position =
        if (currentMetrics == null) {
            Offset.Zero
        } else {
            currentMetrics.contentPoint(pointerX, pointerY)
        }
    return DragAndDropEvent(
        offset = position,
        transferData =
            DragAndDropTransferData(files = droppedFiles.toList(), text = droppedText),
    )
}

private fun NativeWindowHost.key(key: Key, type: KeyEventType, modifiers: Int) {
    platformContext.windowInfo.keyboardModifiers = pointerKeyboardModifiers(modifiers)
    val event =
        KeyEvent(
            key = key,
            type = type,
            isCtrlPressed = modifiers and SdlCtrlMask != 0,
            isMetaPressed = modifiers and SdlMetaMask != 0,
            isAltPressed = modifiers and SdlAltMask != 0,
            isShiftPressed = modifiers and SdlShiftMask != 0,
        )
    if (onPreviewKeyEvent(event)) return
    if (menuBarModel.activateShortcut(event)) return
    if (scene?.sendKeyEvent(event) != true) onKeyEvent(event)
}

private fun NativeWindowHost.textInput(text: String) {
    if (platformContext.commitText(text)) return
    text.forEachCodePoint { codePoint ->
        // SDL_TEXTINPUT is already layout/IME translated. Keep shortcut modifiers off so
        // AltGr and composed input are treated as committed text rather than key commands.
        scene?.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.KeyDown, codePoint = codePoint))
        scene?.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.KeyUp, codePoint = codePoint))
    }
}

