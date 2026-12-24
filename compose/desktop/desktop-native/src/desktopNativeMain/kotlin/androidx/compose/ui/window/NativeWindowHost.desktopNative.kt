@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    org.jetbrains.skiko.InternalSkikoApi::class,
)

package androidx.compose.ui.window

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.ProvideSystemTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.SkiaGraphicsContext
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalPlatformAccentColor
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformRootForTest
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.hasInvalidations
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.viewinterop.GpuInteropRegistry
import androidx.compose.ui.viewinterop.LocalGpuInteropRegistry
import androidx.compose.ui.viewinterop.LocalNativePlatformViewHost
import androidx.compose.ui.viewinterop.LocalNativeViewInvalidationDispatcher
import androidx.compose.ui.viewinterop.NativePlatformViewHost
import androidx.compose.ui.viewinterop.createNativePlatformViewHost
import cnames.structs.SDL_Window
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.atomicfu.atomic
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.alloc
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import nativedesktop.*
import org.jetbrains.skiko.SkiaLayer
import sdl3.SDL_DestroyWindow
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
import sdl3.SDL_GetError
import sdl3.SDL_GetWindowFlags
import sdl3.SDL_GetWindowID
import sdl3.SDL_HitTestResult
import sdl3.SDL_MinimizeWindow
import sdl3.SDL_Point
import sdl3.SDL_SetWindowAlwaysOnTop
import sdl3.SDL_SetWindowBordered
import sdl3.SDL_SetWindowHitTest
import sdl3.SDL_SetWindowModal
import sdl3.SDL_SetWindowParent
import sdl3.SDL_SetWindowPosition
import sdl3.SDL_SetWindowSize
import sdl3.SDL_SetWindowTitle
import sdl3.SDL_ShowWindow
import sdl3.SDL_StartTextInput
import sdl3.SDL_WINDOWPOS_CENTERED
import sdl3.SDL_WINDOW_BORDERLESS
import sdl3.SDL_WINDOW_FULLSCREEN
import sdl3.SDL_WINDOW_HIDDEN
import sdl3.SDL_WINDOW_HIGH_PIXEL_DENSITY
import sdl3.SDL_WINDOW_MAXIMIZED
import sdl3.SDL_WINDOW_RESIZABLE
import sdl3.SDL_WINDOW_TRANSPARENT

/** Receiver scope used by [application], [awaitApplication], and [launchApplication]. */
internal class NativeWindowHost(
    internal val application: NativeApplication,
    val state: WindowState,
    internal val owner: NativeWindowHost? = null,
    internal val modalityType: DialogModalityType = DialogModalityType.Modeless,
) {
    internal var sdlWindow: CPointer<SDL_Window>? = null
    internal var skiaLayer: SkiaLayer? = null
    internal var gpuInteropRegistry: GpuInteropRegistry? = null
    internal var nativePlatformViewHost: NativePlatformViewHost? = null
    internal var scene: androidx.compose.ui.scene.ComposeScene? = null
    internal var chromeScene: androidx.compose.ui.scene.ComposeScene? = null
    internal val captionButtonBounds = mutableMapOf<Int, Rect>()
    internal var chromePointerCaptured = false
    internal var chromeHovered = false
    internal var menuBarHeightPx by mutableIntStateOf(0)
    internal var metrics: RenderMetrics? = null
    internal var platformTitleBarMetricsDensity = 0f
    // Lets the fullscreen caption reveal animate the captionBar/systemBars top inset
    // alongside the caption bar itself.
    internal var titleBarInsetPx: Int = 0
    internal var windowWidth = 1
    internal var windowHeight = 1
    internal var windowId = 0u
    internal var primaryPressed = false
    internal var secondaryPressed = false
    internal var tertiaryPressed = false
    internal var backPressed = false
    internal var forwardPressed = false
    internal var pointerX = 0
    internal var pointerY = 0

    internal data class TouchPoint(val position: Offset, val pressure: Float, val pressed: Boolean)

    internal val touchPoints = mutableMapOf<Long, TouchPoint>()
    internal val droppedFiles = mutableListOf<String>()
    internal var droppedText: String? = null
    internal var dropAccepted = false
    internal val accessibility = createNativeAccessibility(application::dispatchToHost)
    internal val damageTracker = FrameDamageTracker()
    internal val platformContext =
        SdlPlatformContext(
            accessibility = accessibility,
            damageTracker = damageTracker,
            nativePrefetchScheduler = application.prefetchScheduler,
            screenSaverManager = application.screenSaverManager,
            screenOriginInPixels = ::contentScreenOriginInPixels,
            requestWindowFocus = ::requestFocus,
            isWindowTransparentProvider = { hasTransparentWindowBuffer },
            voteFrameRateCallback = { frameRate, frameRateCategory ->
                application.frameRateManager.voteFrameRate(
                    frameRate = frameRate,
                    frameRateCategory = frameRateCategory,
                    maximumFramesPerSecond = displayRefreshRate(),
                )
            },
        ) {
            SkiaGraphicsContext()
        }

    var rootForTestListener: PlatformContext.RootForTestListener?
        get() = platformContext.externalRootForTestListener
        set(value) {
            platformContext.externalRootForTestListener = value
        }

    var applicationRootForTestListener: PlatformContext.RootForTestListener?
        get() = application.rootForTestListener
        set(value) {
            application.rootForTestListener = value
        }

    fun ownsRootForTest(root: PlatformRootForTest): Boolean = platformContext.ownsRootForTest(root)

    fun captureRootForTest(root: PlatformRootForTest, boundsInWindow: Rect?): ImageBitmap =
        application.dispatchToHostBlocking { application.captureRootForTest(root, boundsInWindow) }

    fun <T> runOnUiThread(action: () -> T): T = application.dispatchToHostBlocking(action)

    val isUiThread: Boolean
        get() = application.isHostThread()

    val hasPendingTestWork: Boolean
        get() = application.dispatchToHostBlocking { application.hasPendingTestWork(this) }

    val hasPendingHostWork: Boolean
        get() =
            hasPendingRender ||
                scene?.hasPendingMeasureOrLayout == true ||
                scene?.hasInvalidations() == true ||
                chromeScene?.hasPendingMeasureOrLayout == true ||
                chromeScene?.hasInvalidations() == true

    fun captureCurrentFrame(boundsInWindow: Rect?): ImageBitmap {
        val currentMetrics = checkNotNull(metrics) { "The SDL window has no render metrics" }
        val nativeLayer = checkNotNull(skiaLayer) { "The SDL window has no Skia layer" }
        val surfaceImage =
            nativeLayer
                .nativeSnapshot(currentMetrics.surfacePixelWidth, currentMetrics.surfacePixelHeight)
                .asComposeImageBitmap()
        val fullImage =
            if (currentMetrics.frameInsetsPx == ClientFrameInsets.Zero) {
                surfaceImage
            } else {
                val contentImage =
                    ImageBitmap(currentMetrics.pixelWidth, currentMetrics.pixelHeight)
                Canvas(contentImage)
                    .drawImageRect(
                        image = surfaceImage,
                        srcOffset =
                            IntOffset(
                                currentMetrics.frameInsetsPx.left,
                                currentMetrics.frameInsetsPx.top,
                            ),
                        srcSize = IntSize(currentMetrics.pixelWidth, currentMetrics.pixelHeight),
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(currentMetrics.pixelWidth, currentMetrics.pixelHeight),
                        paint = Paint(),
                    )
                surfaceImage.asSkiaBitmap().close()
                contentImage
            }
        val bounds = boundsInWindow ?: return fullImage
        val left = floor(bounds.left).toInt().coerceIn(0, fullImage.width)
        val top = floor(bounds.top).toInt().coerceIn(0, fullImage.height)
        val right = ceil(bounds.right).toInt().coerceIn(left, fullImage.width)
        val bottom = ceil(bounds.bottom).toInt().coerceIn(top, fullImage.height)
        check(right > left && bottom > top) { "Screenshot bounds are empty: $bounds" }
        val width = right - left
        val height = bottom - top
        val cropped = ImageBitmap(width, height)
        Canvas(cropped)
            .drawImageRect(
                image = fullImage,
                srcOffset = IntOffset(left, top),
                srcSize = IntSize(width, height),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(width, height),
                paint = Paint(),
            )
        fullImage.asSkiaBitmap().close()
        return cropped
    }

    internal var closeRequest: () -> Unit = {}
    internal var currentTitle by mutableStateOf("")
    internal var currentIcon: Painter? = null
    internal var currentVisible = false
    internal var currentTransparent = false
    internal var hasTransparentWindowBuffer = false
    internal var windowShown = false
    internal var currentUndecorated = false
    internal var currentResizable by mutableStateOf(true)
    internal var currentEnabled = true
    internal var currentFocusable = true
    internal var currentAlwaysOnTop = false
    internal var currentTitleBar by mutableStateOf<TitleBar>(TitleBar.Native)
    internal var isDrawingInsideTitleBar by mutableStateOf(false)
    internal var clientFrameInsetsSupported = false
    internal var configuredClientFrameInsets = ClientFrameInsets.Zero
    internal var platformCaptionButtonWidthPx by mutableIntStateOf(0)
    internal var platformTitleBarHeightPx by mutableIntStateOf(0)
    internal var nativeCaptionButtonsBoundsPx by mutableStateOf<Rect?>(null)
    internal val measuredCaptionButtonHeightsPx = IntArray(3)
    internal var customTitleBarHeightPx by mutableIntStateOf(0)
    internal var windowShadowRefreshPending = false
    internal var menuBarModel: NativeMenuModel = NativeMenuModel.Empty
    internal var menuBarRevision by androidx.compose.runtime.mutableIntStateOf(0)
    internal var currentPlacement = WindowPlacement.Floating
    internal var placementBeforeFullscreen = WindowPlacement.Floating
    internal var maximizeRequestPending = false
    internal var placementAfterFullscreenExit: WindowPlacement? = null
    internal var pendingWaylandPlacement: WindowPlacement? = null
    internal var waylandDriver = false
    internal var savedFloatingWidth = 1
    internal var savedFloatingHeight = 1
    internal var pendingWaylandMove = false
    internal var ignoreNextPrimaryRelease = false
    internal var pendingMoveStartX = 0
    internal var pendingMoveStartY = 0
    internal var lastTitleBarClickCounter = 0uL
    internal var lastTitleBarClickX = 0
    internal var lastTitleBarClickY = 0
    internal var currentMinimized = false
    internal var currentPosition: WindowPosition = WindowPosition.PlatformDefault
    // Last placement and size requested through composition that the host has already consumed.
    // The first composition captures [WindowState] before [open] synchronizes it with the
    // compositor, so update() must ignore requests that did not change since window creation.
    internal var consumedPlacementRequest: WindowPlacement? = null
    internal var consumedSizeRequest: DpSize = DpSize.Unspecified
    internal var onPreviewKeyEvent: (KeyEvent) -> Boolean = { false }
    internal var onKeyEvent: (KeyEvent) -> Boolean = { false }
    internal var closed = false
    internal val renderScheduled = atomic(true)
    internal val forcedRenderScheduled = atomic(false)
    internal val exposedFrameRendering = atomic(false)
    internal val rendering = atomic(false)
    internal val renderStats = nativeGetEnvironmentVariable("KTNATIVE_RENDER_STATS") != null
    internal var hitTestReference: StableRef<NativeWindowHost>? = null
    internal val draggableAreas = mutableMapOf<Any, Rect>()

    var isMaximized by androidx.compose.runtime.mutableStateOf(false)
        internal set

    internal val isRenderable: Boolean
        get() = currentVisible && windowShown && !currentMinimized

    val hasPendingRender: Boolean
        get() =
            isRenderable &&
                (renderScheduled.value ||
                    forcedRenderScheduled.value ||
                    scene?.hasInvalidations() == true ||
                    chromeScene?.hasInvalidations() == true)

    fun scheduleExposedRender() {
        forcedRenderScheduled.value = true
        requestRender()
    }

    fun syncMetricsBeforeFrame() {
        if (!isRenderable) return
        val window = sdlWindow ?: return
        val nativeScene = scene ?: return
        val nextMetrics = queryMetrics(window)
        if (nextMetrics != metrics) {
            applyMetricsUpdate(window, nativeScene, nextMetrics)
            forcedRenderScheduled.value = true
        }
    }

    fun renderExposedFrame(widthHint: Int, heightHint: Int) {
        // Native window updates in a SideEffect can synchronously dispatch expose
        // events. Defer their forced repaint until pending composition is applied.
        if (application.frameDispatchInProgress) {
            forcedRenderScheduled.value = true
            requestRender()
            return
        }
        if (!exposedFrameRendering.compareAndSet(expect = false, update = true)) return
        try {
            val window = sdlWindow ?: return
            if (widthHint > 1 && heightHint > 1) {
                val insets = activeClientFrameInsets()
                windowWidth = insets.contentWidth(widthHint)
                windowHeight = insets.contentHeight(heightHint)
            } else {
                memScoped {
                    val width = alloc<IntVar>()
                    val height = alloc<IntVar>()
                    kgl_get_window_size(window, width.ptr, height.ptr)
                    val insets = activeClientFrameInsets()
                    windowWidth = insets.contentWidth(width.value)
                    windowHeight = insets.contentHeight(height.value)
                }
            }
            renderScheduled.value = true
            // Windows dispatches expose events from its blocking live-resize loop. Advance the
            // recomposer here so state derived from LocalWindowInfo is applied before this frame.
            render(forceDraw = true, advanceComposition = IsWindowsHost)
            // Wayland applies pending configure acknowledgements from a frame callback. Present
            // once more from the normal event-loop turn after that callback.
            forcedRenderScheduled.value = true
            renderScheduled.value = true
            application.requestFrame()
        } finally {
            exposedFrameRendering.value = false
        }
    }

    fun requestRender() {
        renderScheduled.value = true
        skiaLayer?.needRender()
        application.requestFrame()
    }

    fun onAccessibilityBusConnected() {
        accessibility.onAccessibilityBusConnected()
    }

    fun flushPendingAccessibility() {
        accessibility.refreshAfterLayout()
    }

    fun updateMenuBar(model: NativeMenuModel) {
        val presentationChanged = menuBarModel.presentationSignature != model.presentationSignature
        menuBarModel = model
        if (presentationChanged) {
            menuBarRevision += 1
            requestRender()
        }
    }

    val scope: FrameWindowScope =
        object : FrameWindowScope {
            override val window = ComposeWindow(this@NativeWindowHost)
        }

    var minimumSize: DpSize = DpSize(1.dp, 1.dp)
        set(value) {
            field = value
            applyMinimumSize()
        }

    var maximumSize: DpSize = DpSize.Unspecified
        set(value) {
            field = value
            applyMaximumSize()
        }

    fun open(
        parentComposition: androidx.compose.runtime.CompositionContext,
        title: String,
        icon: Painter?,
        visible: Boolean,
        transparent: Boolean,
        undecorated: Boolean,
        resizable: Boolean,
        enabled: Boolean,
        focusable: Boolean,
        alwaysOnTop: Boolean,
        titleBar: TitleBar,
        onPreviewKeyEvent: (KeyEvent) -> Boolean,
        onKeyEvent: (KeyEvent) -> Boolean,
        closeRequest: () -> Unit,
        content: @Composable () -> Unit,
    ) {
        try {
            openWindow(
                parentComposition = parentComposition,
                title = title,
                icon = icon,
                visible = visible,
                transparent = transparent,
                undecorated = undecorated,
                resizable = resizable,
                enabled = enabled,
                focusable = focusable,
                alwaysOnTop = alwaysOnTop,
                titleBar = titleBar,
                onPreviewKeyEvent = onPreviewKeyEvent,
                onKeyEvent = onKeyEvent,
                closeRequest = closeRequest,
                content = content,
            )
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    private fun openWindow(
        parentComposition: androidx.compose.runtime.CompositionContext,
        title: String,
        icon: Painter?,
        visible: Boolean,
        transparent: Boolean,
        undecorated: Boolean,
        resizable: Boolean,
        enabled: Boolean,
        focusable: Boolean,
        alwaysOnTop: Boolean,
        titleBar: TitleBar,
        onPreviewKeyEvent: (KeyEvent) -> Boolean,
        onKeyEvent: (KeyEvent) -> Boolean,
        closeRequest: () -> Unit,
        content: @Composable () -> Unit,
    ) {
        this.closeRequest = closeRequest
        val initialSize = state.size
        consumedPlacementRequest = state.placement
        consumedSizeRequest = initialSize
        val defaultSize by lazy { defaultPlatformWindowSize() }
        windowWidth =
            if (initialSize.width.isSpecified) initialSize.width.value.roundToInt().coerceAtLeast(1)
            else defaultSize.first
        windowHeight =
            if (initialSize.height.isSpecified)
                initialSize.height.value.roundToInt().coerceAtLeast(1)
            else defaultSize.second
        savedFloatingWidth = windowWidth
        savedFloatingHeight = windowHeight
        waylandDriver = isWaylandVideoDriver()
        if (!initialSize.width.isSpecified || !initialSize.height.isSpecified) {
            state.size = DpSize(windowWidth.dp, windowHeight.dp)
        }
        val nativeLayer = createNativeSkiaLayer()
        configureNativeGraphics(nativeLayer)
        val needsTransparentClientFrame =
            IsLinuxHost && titleBar !is TitleBar.Native && !undecorated
        clientFrameInsetsSupported = IsLinuxHost && kplatform_window_supports_frame_insets() != 0
        val initialClientFrameInsets =
            clientFrameInsets(
                needsTransparentClientFrame && clientFrameInsetsSupported,
                state.placement,
            )
        val renderWithTransparency = transparent || needsTransparentClientFrame
        // On Linux, apply client-frame insets and borderless mode before the first map so
        // Wayland tiling compositors configure the final window geometry on initial show.
        val deferInitialShow = visible && IsLinuxHost
        val baseFlags =
            SDL_WINDOW_HIGH_PIXEL_DENSITY or
                (if (visible && !deferInitialShow) 0uL else SDL_WINDOW_HIDDEN) or
                (if (undecorated) SDL_WINDOW_BORDERLESS else 0uL) or
                (if (nativeResizeStyleEnabled(resizable, state.placement)) SDL_WINDOW_RESIZABLE
                else 0uL) or
                (if (renderWithTransparency) SDL_WINDOW_TRANSPARENT else 0uL)
        val initialX =
            (state.position as? WindowPosition.Absolute)?.x?.value?.roundToInt()
                ?: SDL_WINDOWPOS_CENTERED.toInt()
        val initialY =
            (state.position as? WindowPosition.Absolute)?.y?.value?.roundToInt()
                ?: SDL_WINDOWPOS_CENTERED.toInt()
        val initialGraphicsFlags = nativeGraphicsWindowFlags(nativeLayer)
        var candidateWindow =
            kplatform_create_window(
                    title,
                    windowWidth + initialClientFrameInsets.horizontal,
                    windowHeight + initialClientFrameInsets.vertical,
                    baseFlags or initialGraphicsFlags,
                    if (clientFrameInsetsSupported) 1 else 0,
                )
                ?.reinterpret<SDL_Window>()
        if (
            candidateWindow == null &&
                initialGraphicsFlags != 0uL &&
                fallbackNativeGraphics(nativeLayer)
        ) {
            candidateWindow =
                kplatform_create_window(
                        title,
                        windowWidth + initialClientFrameInsets.horizontal,
                        windowHeight + initialClientFrameInsets.vertical,
                        baseFlags or nativeGraphicsWindowFlags(nativeLayer),
                        if (clientFrameInsetsSupported) 1 else 0,
                    )
                    ?.reinterpret<SDL_Window>()
        }
        val window =
            candidateWindow ?: error("Could not create window: ${SDL_GetError()?.toKString()}")
        sdlWindow = window
        platformContext.window = window
        windowId = SDL_GetWindowID(window)
        configuredClientFrameInsets =
            if (needsTransparentClientFrame && clientFrameInsetsSupported) {
                ClientFrameInsets(
                    NativeResizeBorder,
                    NativeResizeBorder,
                    NativeResizeBorder,
                    NativeResizeBorder,
                )
            } else {
                ClientFrameInsets.Zero
            }
        applyClientFrameInsets(window, configuredClientFrameInsets)
        SDL_SetWindowPosition(window, initialX, initialY)
        if (renderWithTransparency) {
            check(kplatform_window_set_transparent(window, 1) != 0) {
                "Per-pixel transparency is not supported by the active SDL backend"
            }
        }
        platformContext.nativeDragAndDropManager.attach(window)
        nativePlatformViewHost =
            createNativePlatformViewHost(window) { action ->
                application.dispatchToHost {
                    action()
                    requestRender()
                }
            }
        applyWindowIcon(window, icon)
        if (modalityType != DialogModalityType.Modeless) {
            owner?.sdlWindow?.let { parent ->
                // Some SDL backends (notably the headless test driver) do not implement this hint.
                // Application-level input routing below remains authoritative.
                SDL_SetWindowParent(window, parent)
                SDL_SetWindowModal(window, true)
            }
        }
        SDL_StartTextInput(window)
        currentTitle = title
        currentIcon = icon
        currentVisible = visible
        currentTransparent = transparent
        hasTransparentWindowBuffer = renderWithTransparency
        currentUndecorated = undecorated
        currentResizable = resizable
        currentEnabled = enabled
        currentFocusable = focusable
        currentAlwaysOnTop = alwaysOnTop
        currentTitleBar = titleBar
        currentPlacement = state.placement
        currentMinimized = state.isMinimized
        currentPosition = state.position
        this.onPreviewKeyEvent = onPreviewKeyEvent
        this.onKeyEvent = onKeyEvent
        SDL_SetWindowAlwaysOnTop(window, alwaysOnTop)
        hitTestReference = StableRef.create(this)
        applyDrawingInsideTitleBar(resizeWindowForInsetChange = false)
        configureHitTest()
        applyMinimumSize()
        applyMaximumSize()
        applyTitleBarMode()
        applyPlacement()
        if (deferInitialShow) {
            SDL_ShowWindow(window)
        }
        if (state.isMinimized) SDL_MinimizeWindow(window)
        val initialFlags = SDL_GetWindowFlags(window)
        windowShown = initialFlags and SDL_WINDOW_HIDDEN == 0uL
        isMaximized = initialFlags and SDL_WINDOW_MAXIMIZED != 0uL
        when {
            initialFlags and SDL_WINDOW_FULLSCREEN != 0uL &&
                currentPlacement != WindowPlacement.Fullscreen ->
                applyExternalPlacement(WindowPlacement.Fullscreen, requestRender = false)
            isMaximized && currentPlacement != WindowPlacement.Maximized ->
                applyExternalPlacement(WindowPlacement.Maximized, requestRender = false)
        }
        syncWindowSizeFromSdl(window)
        attachNativeSkiaLayer(
            layer = nativeLayer,
            window = window,
            transparency = renderWithTransparency,
            queryContentScale = { queryMetrics(window).density },
            queryFullscreen = { currentPlacement == WindowPlacement.Fullscreen },
            updateFullscreen = { fullscreen ->
                val placement =
                    if (fullscreen) {
                        WindowPlacement.Fullscreen
                    } else if (currentPlacement == WindowPlacement.Fullscreen) {
                        placementAfterExitingFullscreen(placementBeforeFullscreen)
                    } else {
                        currentPlacement
                    }
                updateCurrentPlacement(placement)
                state.placement = placement
                applyPlacement()
            },
            onRenderRequested = application::requestFrame,
        )
        nativePlatformViewHost?.onRenderLayerAttached()
        skiaLayer = nativeLayer
        gpuInteropRegistry =
            if (nativeLayer.nativeRenderApi == org.jetbrains.skiko.GraphicsApi.OPENGL) {
                GpuInteropRegistry(nativeLayer)
            } else {
                null
            }

        val initialMetrics = queryMetrics(window)
        metrics = initialMetrics
        val nativeScene =
            CanvasLayersComposeScene(
                frameRecomposer = application.frameRecomposer,
                density = Density(initialMetrics.density),
                size = IntSize(initialMetrics.pixelWidth, initialMetrics.pixelHeight),
                platformContext = platformContext,
                invalidateLayout = ::requestRender,
                invalidateDraw = ::requestRender,
            )
        val nativeChromeScene =
            CanvasLayersComposeScene(
                frameRecomposer = application.frameRecomposer,
                density = Density(initialMetrics.density),
                size = IntSize(initialMetrics.pixelWidth, initialMetrics.pixelHeight),
                platformContext = platformContext,
                invalidateLayout = ::requestRender,
                invalidateDraw = ::requestRender,
            )
        platformContext.windowInfo.isWindowFocused =
            focusable && SDL_GetWindowFlags(window) and sdl3.SDL_WINDOW_INPUT_FOCUS != 0uL
        platformContext.updateLifecycle(
            isVisible = currentVisible && windowShown,
            isMinimized = currentMinimized,
        )
        updateWindowInfo(initialMetrics)
        accessibility.open(title)
        updateAccessibility(initialMetrics)
        scene = nativeScene
        chromeScene = nativeChromeScene
        nativePlatformViewHost?.setInteropHitTest { surfacePosition ->
            val currentMetrics = metrics ?: return@setInteropHitTest null
            nativeScene.hitTestInteropTarget(
                currentMetrics.contentPoint(
                    surfacePosition.x.roundToInt(),
                    surfacePosition.y.roundToInt(),
                )
            )
        }
        nativeLayer.setNativeRenderDelegate { canvas, surfaceW, surfaceH, _ ->
            renderNativeFrame(canvas, surfaceW, surfaceH, nativeScene, nativeChromeScene)
        }
        nativeScene.setContent(parentComposition) { WindowSceneContent(content) }
        nativeChromeScene.setContent(parentComposition) { WindowChromeSceneContent() }
        println("$title: ${initialMetrics.description()}")
        println("$title: ${nativeLayer.nativeRendererDescription}")
        println("$title: ${nativeLayer.nativeDiagnosticsDescription()}")
    }

    @Composable
    private fun WindowSceneContent(content: @Composable () -> Unit) {
        ProvideSystemTheme(application.systemDarkThemeState.value) {
            androidx.compose.runtime.CompositionLocalProvider(
                LocalPlatformAccentColor provides application.systemAccentColorState.value,
                LocalNativeWindowHost provides this@NativeWindowHost,
                LocalGpuInteropRegistry provides gpuInteropRegistry,
                LocalNativePlatformViewHost provides nativePlatformViewHost,
                LocalNativeViewInvalidationDispatcher provides ::dispatchNativeViewInvalidation,
            ) {
                WindowSceneLayout(content)
            }
        }
    }

    @Composable
    private fun WindowSceneLayout(content: @Composable () -> Unit) {
        @Suppress("UNUSED_VARIABLE") val revision = menuBarRevision
        Box(Modifier.fillMaxSize().then(nativePlatformViewHost?.rootModifier ?: Modifier)) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.onGloballyPositioned { menuBarHeightPx = it.size.height }) {
                    NativeWindowMenuBar(menuBarModel)
                }
                Box(Modifier.fillMaxWidth().weight(1f)) { content() }
            }
        }
    }

    @Composable
    private fun WindowChromeSceneContent() {
        ProvideSystemTheme(application.systemDarkThemeState.value) {
            androidx.compose.runtime.CompositionLocalProvider(
                LocalPlatformAccentColor provides application.systemAccentColorState.value,
                LocalNativeWindowHost provides this@NativeWindowHost,
            ) {
                WindowChromeOverlay()
            }
        }
    }

    private fun dispatchNativeViewInvalidation(block: () -> Unit) {
        application.dispatchToHost {
            block()
            requestRender()
        }
    }

    fun update(
        title: String,
        icon: Painter?,
        visible: Boolean,
        transparent: Boolean,
        undecorated: Boolean,
        resizable: Boolean,
        enabled: Boolean,
        focusable: Boolean,
        alwaysOnTop: Boolean,
        titleBar: TitleBar,
        onPreviewKeyEvent: (KeyEvent) -> Boolean,
        onKeyEvent: (KeyEvent) -> Boolean,
        requestedPlacement: WindowPlacement,
        requestedMinimized: Boolean,
        requestedPosition: WindowPosition,
        requestedSize: DpSize,
    ) {
        val window = sdlWindow ?: return
        if (title != currentTitle) {
            SDL_SetWindowTitle(window, title)
            currentTitle = title
        }
        if (icon != currentIcon) {
            applyWindowIcon(window, icon)
            currentIcon = icon
        }
        check(transparent == currentTransparent)
        if (visible != currentVisible) {
            applyVisibilityChange(window, visible, requestedMinimized)
        }
        var frameConfigurationChanged = false
        if (undecorated != currentUndecorated) {
            SDL_SetWindowBordered(window, !undecorated)
            currentUndecorated = undecorated
            frameConfigurationChanged = true
        }
        if (titleBar != currentTitleBar) {
            currentTitleBar = titleBar
            frameConfigurationChanged = true
        }
        if (frameConfigurationChanged) {
            applyDrawingInsideTitleBar()
            applyTitleBarMode()
            configureHitTest()
            requestRender()
        }
        if (resizable != currentResizable) {
            currentResizable = resizable
            applyResizable()
            configureHitTest()
            requestRender()
        }
        if (enabled != currentEnabled) {
            currentEnabled = enabled
            if (!enabled) {
                clearPointerButtons()
                touchPoints.clear()
            }
            requestRender()
        }
        if (focusable != currentFocusable) {
            currentFocusable = focusable
            requestRender()
        }
        platformContext.windowInfo.isWindowFocused =
            focusable && SDL_GetWindowFlags(window) and sdl3.SDL_WINDOW_INPUT_FOCUS != 0uL
        this.onPreviewKeyEvent = onPreviewKeyEvent
        this.onKeyEvent = onKeyEvent
        if (alwaysOnTop != currentAlwaysOnTop) {
            SDL_SetWindowAlwaysOnTop(window, alwaysOnTop)
            currentAlwaysOnTop = alwaysOnTop
        }
        val placementRequestChanged = requestedPlacement != consumedPlacementRequest
        consumedPlacementRequest = requestedPlacement
        if (placementRequestChanged && requestedPlacement != currentPlacement) {
            requestPlacementTransition(requestedPlacement)
        }
        if (requestedMinimized != currentMinimized) {
            applyMinimizedChange(window, requestedMinimized)
        }
        platformContext.updateLifecycle(
            isVisible = currentVisible && windowShown,
            isMinimized = currentMinimized,
        )
        if (
            currentPlacement.persistsFloatingGeometry() &&
                requestedPosition != currentPosition &&
                requestedPosition is WindowPosition.Absolute
        ) {
            val position = requestedPosition
            SDL_SetWindowPosition(
                window,
                position.x.value.roundToInt(),
                position.y.value.roundToInt(),
            )
            currentPosition = position
            requestRender()
        }
        val requestedWidth =
            if (requestedSize.width.isSpecified)
                requestedSize.width.value.roundToInt().coerceAtLeast(1)
            else windowWidth
        val requestedHeight =
            if (requestedSize.height.isSpecified)
                requestedSize.height.value.roundToInt().coerceAtLeast(1)
            else windowHeight
        // Keep size requests made while maximized or fullscreen pending until floating geometry
        // is active again.
        if (currentPlacement.persistsFloatingGeometry()) {
            val sizeRequestChanged = requestedSize != consumedSizeRequest
            consumedSizeRequest = requestedSize
            if (
                sizeRequestChanged &&
                    (requestedWidth != windowWidth || requestedHeight != windowHeight)
            ) {
                windowWidth = requestedWidth
                windowHeight = requestedHeight
                val insets = activeClientFrameInsets()
                SDL_SetWindowSize(
                    window,
                    requestedWidth + insets.horizontal,
                    requestedHeight + insets.vertical,
                )
                requestRender()
            }
        }
        updateAccessibility()
    }

    internal val nativeWindow: CPointer<SDL_Window>?
        get() = sdlWindow

    internal val documentRoot: NativeWindowHost
        get() = owner?.documentRoot ?: this

    private fun isDescendantOf(candidate: NativeWindowHost): Boolean {
        var current = owner
        while (current != null) {
            if (current === candidate) return true
            current = current.owner
        }
        return false
    }

    fun blocksInputTo(target: NativeWindowHost): Boolean =
        modalityBlocksInput(
            modalityType = modalityType,
            modalActive = isRenderable,
            sameDocument = owner != null && target.documentRoot === owner.documentRoot,
            targetIsModalOrDescendant = target === this || target.isDescendantOf(this),
        )

    fun owns(event: SDL_Event): Boolean =
        when (event.type) {
            SDL_EVENT_WINDOW_CLOSE_REQUESTED.toUInt(),
            SDL_EVENT_WINDOW_SHOWN.toUInt(),
            SDL_EVENT_WINDOW_EXPOSED.toUInt(),
            SDL_EVENT_WINDOW_HIDDEN.toUInt(),
            SDL_EVENT_WINDOW_ENTER_FULLSCREEN.toUInt(),
            SDL_EVENT_WINDOW_LEAVE_FULLSCREEN.toUInt(),
            SDL_EVENT_WINDOW_MAXIMIZED.toUInt(),
            SDL_EVENT_WINDOW_MINIMIZED.toUInt(),
            SDL_EVENT_WINDOW_RESTORED.toUInt(),
            SDL_EVENT_WINDOW_MOVED.toUInt(),
            SDL_EVENT_WINDOW_FOCUS_GAINED.toUInt(),
            SDL_EVENT_WINDOW_FOCUS_LOST.toUInt(),
            SDL_EVENT_WINDOW_MOUSE_ENTER.toUInt(),
            SDL_EVENT_WINDOW_MOUSE_LEAVE.toUInt(),
            SDL_EVENT_WINDOW_RESIZED.toUInt(),
            SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED.toUInt() -> event.window.windowID == windowId
            SDL_EVENT_KEY_DOWN.toUInt(),
            SDL_EVENT_KEY_UP.toUInt() -> event.key.windowID == windowId
            SDL_EVENT_TEXT_INPUT.toUInt() -> event.text.windowID == windowId
            SDL_EVENT_TEXT_EDITING.toUInt() -> event.edit.windowID == windowId
            SDL_EVENT_MOUSE_MOTION.toUInt() -> event.motion.windowID == windowId
            SDL_EVENT_MOUSE_WHEEL.toUInt() -> event.wheel.windowID == windowId
            SDL_EVENT_MOUSE_BUTTON_DOWN.toUInt(),
            SDL_EVENT_MOUSE_BUTTON_UP.toUInt() -> event.button.windowID == windowId
            SDL_EVENT_FINGER_DOWN.toUInt(),
            SDL_EVENT_FINGER_MOTION.toUInt(),
            SDL_EVENT_FINGER_UP.toUInt() -> event.tfinger.windowID == windowId
            SDL_EVENT_DROP_BEGIN.toUInt(),
            SDL_EVENT_DROP_COMPLETE.toUInt(),
            SDL_EVENT_DROP_FILE.toUInt(),
            SDL_EVENT_DROP_TEXT.toUInt() -> event.drop.windowID == windowId
            else -> false
        }


    private fun renderNativeFrame(
        canvas: org.jetbrains.skia.Canvas,
        surfaceW: Int,
        surfaceH: Int,
        nativeScene: androidx.compose.ui.scene.ComposeScene,
        nativeChromeScene: androidx.compose.ui.scene.ComposeScene,
    ) {
        canvas.clear(if (hasTransparentWindowBuffer) 0x00000000 else 0xFF000000.toInt())
        val currentMetrics = metrics
        val hasFrameInsets =
            currentMetrics != null && currentMetrics.frameInsetsPx != ClientFrameInsets.Zero
        val contentWidth = (currentMetrics?.pixelWidth ?: surfaceW).toFloat()
        val contentHeight = (currentMetrics?.pixelHeight ?: surfaceH).toFloat()
        val density = currentMetrics?.density ?: 1f
        val drawRoundedFrame =
            IsLinuxHost &&
                isDrawingInsideTitleBar &&
                currentPlacement == WindowPlacement.Floating &&
                contentWidth > 0f &&
                contentHeight > 0f
        val cornerRadiusPx = NativeWindowCornerRadius.value * density
        canvas.save()
        try {
            if (hasFrameInsets && currentMetrics != null) {
                canvas.translate(
                    currentMetrics.frameInsetsPx.left.toFloat(),
                    currentMetrics.frameInsetsPx.top.toFloat(),
                )
            }
            if (drawRoundedFrame) {
                canvas.clipRRect(
                    org.jetbrains.skia.RRect.makeXYWH(
                        0f,
                        0f,
                        contentWidth,
                        contentHeight,
                        cornerRadiusPx,
                    ),
                    antiAlias = true,
                )
            }
            val composeCanvas = canvas.asComposeCanvas()
            nativeScene.draw(composeCanvas)
            nativeChromeScene.draw(composeCanvas)
            if (drawRoundedFrame) {
                drawRoundedFrameBorder(canvas, contentWidth, contentHeight, cornerRadiusPx, density)
            }
        } finally {
            canvas.restore()
        }
    }

    private fun drawRoundedFrameBorder(
        canvas: org.jetbrains.skia.Canvas,
        contentWidth: Float,
        contentHeight: Float,
        cornerRadiusPx: Float,
        density: Float,
    ) {
        val strokeWidth = density.coerceAtLeast(1f)
        val halfStroke = strokeWidth / 2f
        val borderRadius = (cornerRadiusPx - halfStroke).coerceAtLeast(0f)
        val borderPaint =
            org.jetbrains.skia.Paint().apply {
                mode = org.jetbrains.skia.PaintMode.STROKE
                this.strokeWidth = strokeWidth
                isAntiAlias = true
                color = Color.Gray.copy(alpha = 0.38f).toArgb()
            }
        try {
            canvas.drawRRect(
                org.jetbrains.skia.RRect.makeXYWH(
                    halfStroke,
                    halfStroke,
                    (contentWidth - strokeWidth).coerceAtLeast(0f),
                    (contentHeight - strokeWidth).coerceAtLeast(0f),
                    borderRadius,
                ),
                borderPaint,
            )
        } finally {
            borderPaint.close()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        val nativeLayer = skiaLayer
        if (nativeLayer?.nativeRenderApi == org.jetbrains.skiko.GraphicsApi.OPENGL) {
            nativeLayer.withNativeOpenGlContext {
                chromeScene?.close()
                scene?.close()
            }
        } else {
            chromeScene?.close()
            scene?.close()
        }
        chromeScene = null
        scene = null
        captionButtonBounds.clear()
        accessibility.close()
        sdlWindow?.let {
            SDL_SetWindowHitTest(it, null, null)
            if (IsLinuxHost) kplatform_window_set_shadow(it, 0)
            kplatform_window_allow_drawing_inside_title_bar(it, 0)
        }
        platformContext.nativeDragAndDropManager.close()
        platformContext.close()
        hitTestReference?.dispose()
        hitTestReference = null
        gpuInteropRegistry = null
        skiaLayer?.detach()
        skiaLayer = null
        nativePlatformViewHost?.setInteropHitTest(null)
        nativePlatformViewHost?.close()
        nativePlatformViewHost = null
        sdlWindow?.let { SDL_DestroyWindow(it) }
        sdlWindow = null
        platformContext.window = null
    }

    internal fun updateLifecycle() {
        platformContext.updateLifecycle(
            isVisible = currentVisible && windowShown,
            isMinimized = currentMinimized,
        )
        updateAccessibility()
    }
}


internal val NativeWindowHitTest =
    staticCFunction { _: CPointer<SDL_Window>?, point: CPointer<SDL_Point>?, data: COpaquePointer?
        ->
        if (point == null || data == null) {
            SDL_HitTestResult.SDL_HITTEST_NORMAL
        } else {
            data.asStableRef<NativeWindowHost>().get().hitTest(point.pointed.x, point.pointed.y)
        }
    }

