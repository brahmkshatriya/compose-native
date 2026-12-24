@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    org.jetbrains.skiko.InternalSkikoApi::class,
)

package androidx.compose.ui.window

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ComposableOpenTarget
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.isDialogAnimationEnabled
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformDispatcherRegistry
import androidx.compose.ui.platform.PlatformRootForTest
import androidx.compose.ui.platform.clearSkikoComposeImplementation
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import cnames.structs.SDL_Window
import kotlin.coroutines.CoroutineContext
import kotlin.system.exitProcess
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.get
import kotlinx.cinterop.plus
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import nativedesktop.*
import sdl3.SDL_CreateSurfaceFrom
import sdl3.SDL_DestroySurface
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
import sdl3.SDL_Event
import sdl3.SDL_GetError
import sdl3.SDL_Init
import sdl3.SDL_PIXELFORMAT_ARGB8888
import sdl3.SDL_Quit
import sdl3.SDL_SetWindowIcon

/** Receiver scope used by [application], [awaitApplication], and [launchApplication]. */
internal val LocalNativeWindowHost = staticCompositionLocalOf<NativeWindowHost?> { null }

/**
 * Composes a native platform dialog in the current composition.
 *
 * When [DialogWindow] enters the composition, a native dialog is created and receives focus. When
 * it leaves the composition, the dialog is disposed and closed.
 *
 * By default the dialog is document-modal, so it blocks input to the owner window in whose
 * composition it was created. Use [modalityType] to change that behavior.
 *
 * @param onCloseRequest called when the user requests that the dialog close. The callback must
 *   decide what should happen, for example by removing [DialogWindow] from the composition.
 * @param state the state object used to control and observe the dialog position and size
 * @param visible whether the dialog is visible. Hiding a dialog preserves its state and native
 *   resources until it leaves the composition.
 * @param title the title shown by the platform window decoration
 * @param icon the window icon on platforms that support per-window icons
 * @param undecorated whether the platform decoration is disabled
 * @param transparent whether the dialog background may be transparent. Transparent dialogs must be
 *   undecorated.
 * @param resizable whether the user can resize the dialog. The application can still resize it by
 *   changing [state].
 * @param enabled whether the dialog reacts to input events
 * @param focusable whether the dialog can receive input focus
 * @param alwaysOnTop whether the dialog stays above other application windows and dialogs
 * @param modalityType which application windows are blocked while this dialog is visible
 * @param onPreviewKeyEvent invoked before a key event is dispatched to [content]. Return true to
 *   consume the event.
 * @param onKeyEvent invoked after a key event was offered to [content], if it was not consumed.
 *   Return true to consume the event.
 * @param content composable content of the dialog
 */
@Composable
@ComposableOpenTarget(-1)
fun DialogWindow(
    onCloseRequest: () -> Unit,
    state: DialogState = rememberDialogState(),
    visible: Boolean = true,
    title: String = "Untitled",
    icon: Painter? = null,
    undecorated: Boolean = false,
    transparent: Boolean = false,
    resizable: Boolean = true,
    enabled: Boolean = true,
    focusable: Boolean = true,
    alwaysOnTop: Boolean = false,
    modalityType: DialogModalityType = DialogModalityType.DocumentModal,
    onPreviewKeyEvent: (KeyEvent) -> Boolean = { false },
    onKeyEvent: (KeyEvent) -> Boolean = { false },
    content: @Composable DialogWindowScope.() -> Unit,
) {
    val windowState = remember(state) { DialogWindowState(state) }
    val owner = LocalNativeWindowHost.current
    WindowImpl(
        onCloseRequest = onCloseRequest,
        state = windowState,
        visible = visible,
        title = title,
        icon = icon,
        undecorated = undecorated,
        transparent = transparent,
        resizable = resizable,
        enabled = enabled,
        focusable = focusable,
        alwaysOnTop = alwaysOnTop,
        titleBar = TitleBar.Native,
        owner = owner,
        modalityType = modalityType,
        onPreviewKeyEvent = onPreviewKeyEvent,
        onKeyEvent = onKeyEvent,
    ) {
        val frameScope = this
        val dialogScope =
            remember(frameScope.window) {
                object : DialogWindowScope {
                    override val window = ComposeDialog(frameScope.window.host)
                }
            }
        content(dialogScope)
    }
}

internal val LocalNativeApplication =
    staticCompositionLocalOf<NativeApplication> {
        error("Window must be called inside application")
    }

/**
 * Composes a native platform window in the current composition.
 *
 * When [Window] enters the composition, a native window is created. When it leaves the composition,
 * the window is disposed and closed. Initial size, position, placement, and minimized state are
 * controlled by [state], which is also updated when the user changes the native window.
 *
 * [onCloseRequest] does not close the window automatically. A typical application removes the
 * window from the composition or calls [ApplicationScope.exitApplication].
 *
 * @param onCloseRequest called when the user requests that the window close
 * @param state the state object used to control and observe the window
 * @param visible whether the window is visible. Hiding a window preserves its state and native
 *   resources until it leaves the composition.
 * @param title the title shown by the platform window decoration
 * @param icon the window icon on platforms that support per-window icons
 * @param undecorated whether the platform decoration is disabled
 * @param transparent whether the window background may be transparent. Transparent windows must be
 *   undecorated.
 * @param resizable whether the user can resize the window. The application can still resize it by
 *   changing [state].
 * @param enabled whether the window reacts to input events
 * @param focusable whether the window can receive input focus
 * @param alwaysOnTop whether the window stays above other application windows and dialogs
 * @param titleBar how the title bar is presented. [TitleBar.Native] keeps the system title bar.
 *   [TitleBar.Auto] extends the client area into the title bar with platform-default caption
 *   controls (native traffic lights on macOS, Compose-drawn controls on Linux and Windows), while
 *   [TitleBar.Custom] draws caller-provided caption controls in Compose. This has no effect on
 *   undecorated windows.
 * @param onPreviewKeyEvent invoked before a key event is dispatched to [content]. Return true to
 *   consume the event.
 * @param onKeyEvent invoked after a key event was offered to [content], if it was not consumed.
 *   Return true to consume the event.
 * @param content composable content of the window
 */
@Composable
@ComposableOpenTarget(-1)
fun Window(
    onCloseRequest: () -> Unit,
    state: WindowState = rememberWindowState(),
    visible: Boolean = true,
    title: String = "Untitled",
    icon: Painter? = null,
    undecorated: Boolean = false,
    transparent: Boolean = false,
    resizable: Boolean = true,
    enabled: Boolean = true,
    focusable: Boolean = true,
    alwaysOnTop: Boolean = false,
    titleBar: TitleBar = TitleBar.Native,
    onPreviewKeyEvent: (KeyEvent) -> Boolean = { false },
    onKeyEvent: (KeyEvent) -> Boolean = { false },
    content: @Composable FrameWindowScope.() -> Unit,
) =
    WindowImpl(
        onCloseRequest = onCloseRequest,
        state = state,
        visible = visible,
        title = title,
        icon = icon,
        undecorated = undecorated,
        transparent = transparent,
        resizable = resizable,
        enabled = enabled,
        focusable = focusable,
        alwaysOnTop = alwaysOnTop,
        titleBar = titleBar,
        owner = null,
        modalityType = DialogModalityType.Modeless,
        onPreviewKeyEvent = onPreviewKeyEvent,
        onKeyEvent = onKeyEvent,
        content = content,
    )

@Composable
@ComposableOpenTarget(-1)
private fun WindowImpl(
    onCloseRequest: () -> Unit,
    state: WindowState,
    visible: Boolean,
    title: String,
    icon: Painter?,
    undecorated: Boolean,
    transparent: Boolean,
    resizable: Boolean,
    enabled: Boolean,
    focusable: Boolean,
    alwaysOnTop: Boolean,
    titleBar: TitleBar,
    owner: NativeWindowHost?,
    modalityType: DialogModalityType,
    onPreviewKeyEvent: (KeyEvent) -> Boolean,
    onKeyEvent: (KeyEvent) -> Boolean,
    content: @Composable FrameWindowScope.() -> Unit,
) {
    require(!transparent || undecorated) { "Transparent top-level windows must be undecorated" }
    val application = LocalNativeApplication.current
    val parentComposition = rememberCompositionContext()
    val currentContent = rememberUpdatedState(content)
    val currentCloseRequest = rememberUpdatedState(onCloseRequest)
    val titleBarWindowKey = titleBarWindowRecreationKey(titleBar)
    val host =
        remember(application, state, owner, modalityType, transparent, titleBarWindowKey) {
            NativeWindowHost(application, state, owner, modalityType)
        }
    val requestedPlacement = state.placement
    val requestedMinimized = state.isMinimized
    val requestedPosition = state.position
    val requestedSize = state.size

    DisposableEffect(host) {
        host.open(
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
            closeRequest = { currentCloseRequest.value() },
            content = { currentContent.value(host.scope) },
        )
        application.add(host)
        onDispose { application.remove(host) }
    }
    SideEffect {
        host.update(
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
            requestedPlacement = requestedPlacement,
            requestedMinimized = requestedMinimized,
            requestedPosition = requestedPosition,
            requestedSize = requestedSize,
        )
    }
}

internal class RasterizedWindowIcon(private val delegate: ImageBitmap) :
    ImageBitmap by delegate, AutoCloseable {
    override fun close() {
        delegate.asSkiaBitmap().close()
    }
}

internal fun rasterizeWindowIcon(painter: Painter, size: Int = 64): RasterizedWindowIcon {
    require(size > 0) { "Window icon size must be positive" }
    val image = ImageBitmap(size, size)
    CanvasDrawScope().draw(
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
        canvas = Canvas(image),
        size = Size(size.toFloat(), size.toFloat()),
    ) {
        with(painter) { draw(Size(size.toFloat(), size.toFloat())) }
    }
    return RasterizedWindowIcon(image)
}

internal fun applyWindowIcon(window: CPointer<SDL_Window>, painter: Painter?) {
    if (painter == null) {
        SDL_SetWindowIcon(window, null)
        return
    }
    rasterizeWindowIcon(painter).use { image ->
        val pixels = IntArray(image.width * image.height)
        image.readPixels(pixels)
        pixels.usePinned { pinned ->
            val surface =
                SDL_CreateSurfaceFrom(
                    image.width,
                    image.height,
                    SDL_PIXELFORMAT_ARGB8888,
                    pinned.addressOf(0),
                    image.width * 4,
                ) ?: error("Could not create SDL window icon: ${SDL_GetError()?.toKString()}")
            try {
                SDL_SetWindowIcon(window, surface)
            } finally {
                SDL_DestroySurface(surface)
            }
        }
    }
}

internal fun modalityBlocksInput(
    modalityType: DialogModalityType,
    modalActive: Boolean,
    sameDocument: Boolean,
    targetIsModalOrDescendant: Boolean,
): Boolean {
    if (!modalActive || targetIsModalOrDescendant) return false
    return when (modalityType) {
        DialogModalityType.ApplicationModal -> true
        DialogModalityType.DocumentModal -> sameDocument
        else -> false
    }
}

internal fun SDL_Event.isUserInputEvent(): Boolean =
    when (type) {
        SDL_EVENT_KEY_DOWN.toUInt(),
        SDL_EVENT_KEY_UP.toUInt(),
        SDL_EVENT_TEXT_INPUT.toUInt(),
        SDL_EVENT_TEXT_EDITING.toUInt(),
        SDL_EVENT_MOUSE_MOTION.toUInt(),
        SDL_EVENT_MOUSE_WHEEL.toUInt(),
        SDL_EVENT_MOUSE_BUTTON_DOWN.toUInt(),
        SDL_EVENT_MOUSE_BUTTON_UP.toUInt(),
        SDL_EVENT_FINGER_DOWN.toUInt(),
        SDL_EVENT_FINGER_MOTION.toUInt(),
        SDL_EVENT_FINGER_UP.toUInt(),
        SDL_EVENT_DROP_BEGIN.toUInt(),
        SDL_EVENT_DROP_COMPLETE.toUInt(),
        SDL_EVENT_DROP_FILE.toUInt(),
        SDL_EVENT_DROP_TEXT.toUInt() -> true
        else -> false
    }

internal fun configureNativeComposeUiFlags() {
    ComposeUiFlags.isDialogAnimationEnabled = true
}

/**
 * Entry point for a native Compose desktop application.
 *
 * This function initializes the native desktop runtime, starts the application composition, and
 * blocks until [ApplicationScope.exitApplication] is called or the application composition ends.
 * Windows and dialogs can be created declaratively from [content].
 *
 * Set [exitProcessOnExit] to false when code must continue running after the Compose application
 * has finished.
 *
 * @param exitProcessOnExit whether the process is terminated after the application exits
 * @param content the application-level composable content
 */
fun application(
    exitProcessOnExit: Boolean = true,
    content: @Composable ApplicationScope.() -> Unit,
) {
    runDesktopNativeApplication(
        exitProcessOnExit = exitProcessOnExit,
        parentJob = null,
        content = content,
    )
}

/**
 * Runs a native Compose desktop application without terminating the process when it exits.
 *
 * This is the suspending counterpart of [application] with exit-process behavior disabled.
 *
 * @param content the application-level composable content
 */
suspend fun awaitApplication(content: @Composable ApplicationScope.() -> Unit) {
    val context = currentCoroutineContext()
    context.ensureActive()
    runDesktopNativeApplication(
        exitProcessOnExit = false,
        parentJob = context[Job],
        content = content,
    )
    currentCoroutineContext().ensureActive()
}

/**
 * Launches a native Compose desktop application in this [CoroutineScope].
 *
 * The returned [Job] completes when the application exits.
 *
 * @param content the application-level composable content
 */
fun CoroutineScope.launchApplication(content: @Composable ApplicationScope.() -> Unit): Job =
    launch {
        awaitApplication(content)
    }

private fun runDesktopNativeApplication(
    exitProcessOnExit: Boolean,
    parentJob: Job?,
    content: @Composable ApplicationScope.() -> Unit,
) {
    if (nativeGetEnvironmentVariable("KTNATIVE_INPUT_SELF_TEST") != null) {
        runNativeInputSelfTests()
        return
    }
    registerSkikoComposeImplementation()
    var sdlInitialized = false
    var desktopIntegrationInstalled = false
    var nativeApplication: NativeApplication? = null
    var completionHandle: DisposableHandle? = null
    var restoreMainDispatcher: (() -> Unit)? = null
    var previousPostDelayedDispatcher: CoroutineContext? = null
    try {
        configureNativeComposeUiFlags()
        configureNativeSdlEnvironment()
        NativeScreenSaverManager.configureDefaultPolicy()
        check(SDL_Init(sdl3.SDL_INIT_VIDEO)) {
            "SDL initialization failed: ${SDL_GetError()?.toKString()}"
        }
        sdlInitialized = true
        NativeDesktopIntegration.install()
        desktopIntegrationInstalled = true
        val isWindowSelfTest = nativeGetEnvironmentVariable("KTNATIVE_WINDOW_SELF_TEST") != null
        if (isWindowSelfTest) NativeWindowSelfTestRootListener.reset()
        val app = NativeApplication()
        nativeApplication = app
        completionHandle = parentJob?.invokeOnCompletion { app.exitApplication() }
        restoreMainDispatcher =
            NativeDesktopMainDispatcherInstaller.install(app.mainDispatcher)
        previousPostDelayedDispatcher = PlatformDispatcherRegistry.postDelayedDispatcher()
        PlatformDispatcherRegistry.installPostDelayedDispatcher(app.mainDispatcher)
        app.run(
            when {
                nativeGetEnvironmentVariable("KTNATIVE_DESKTOP_SELF_TEST") != null ->
                    NativeDesktopSelfTestContent
                isWindowSelfTest -> NativeWindowSelfTestContent
                else -> content
            }
        )
        if (isWindowSelfTest) NativeWindowSelfTestRootListener.checkDisposed()
    } finally {
        completionHandle?.dispose()
        nativeApplication?.close()
        previousPostDelayedDispatcher?.let {
            PlatformDispatcherRegistry.installPostDelayedDispatcher(it)
        }
        restoreMainDispatcher?.invoke()
        if (desktopIntegrationInstalled) {
            NativeDesktopIntegration.close()
        }
        if (sdlInitialized) {
            SDL_Quit()
        }
        clearSkikoComposeImplementation()
    }
    if (exitProcessOnExit) exitProcess(0)
}

internal object NativeWindowSelfTestRootListener : PlatformContext.RootForTestListener {
    private val activeRoots = mutableSetOf<PlatformRootForTest>()
    private var createdCount = 0
    private var disposedCount = 0

    fun reset() {
        activeRoots.clear()
        createdCount = 0
        disposedCount = 0
    }

    override fun onRootForTestCreated(root: PlatformRootForTest) {
        check(activeRoots.add(root)) { "Compose test root was registered more than once" }
        createdCount += 1
    }

    override fun onRootForTestDisposed(root: PlatformRootForTest) {
        check(activeRoots.remove(root)) { "Unknown Compose test root was disposed" }
        disposedCount += 1
    }

    fun checkRegistered() {
        check(createdCount > 0 && activeRoots.isNotEmpty()) {
            "The SDL window did not expose a Compose root to the test listener"
        }
    }

    fun checkDisposed() {
        check(createdCount > 0) { "No Compose test root was registered" }
        check(activeRoots.isEmpty() && disposedCount == createdCount) {
            "Compose test roots leaked: created=$createdCount disposed=$disposedCount " +
                "active=${activeRoots.size}"
        }
        println("Native window test root lifecycle passed: $createdCount root(s)")
    }
}

internal val NativeWindowSelfTestContent: @Composable ApplicationScope.() -> Unit = {
    val applicationScope = this
    Window(
        onCloseRequest = ::exitApplication,
        state = rememberWindowState(size = DpSize(320.dp, 200.dp)),
        visible = false,
        title = "Native window test A",
        undecorated = true,
        transparent = true,
    ) {}
    Window(
        onCloseRequest = ::exitApplication,
        state = rememberWindowState(size = DpSize(360.dp, 240.dp)),
        visible = false,
        title = "Native window test B",
    ) {
        val composeWindow = window
        SideEffect {
            composeWindow.rootForTestListener = NativeWindowSelfTestRootListener
            NativeWindowSelfTestRootListener.checkRegistered()
            applicationScope.exitApplication()
        }
    }
}

/**
 * Entry point for a native Compose application containing a single top-level [Window].
 *
 * Use [application] directly when the application needs multiple top-level windows or custom
 * window-closing behavior.
 *
 * Set [exitProcessOnExit] to false when code must continue running after the window is closed.
 *
 * @param state the state object used to control and observe the window
 * @param visible whether the window is visible
 * @param title the title shown by the platform window decoration
 * @param icon the window icon on platforms that support per-window icons
 * @param undecorated whether the platform decoration is disabled
 * @param transparent whether the window background may be transparent. Transparent windows must be
 *   undecorated.
 * @param resizable whether the user can resize the window. The application can still resize it by
 *   changing [state].
 * @param enabled whether the window reacts to input events
 * @param focusable whether the window can receive input focus
 * @param alwaysOnTop whether the window stays above other application windows and dialogs
 * @param titleBar how the title bar is presented. See [TitleBar].
 * @param onPreviewKeyEvent invoked before a key event is dispatched to [content]. Return true to
 *   consume the event.
 * @param onKeyEvent invoked after a key event was offered to [content], if it was not consumed.
 *   Return true to consume the event.
 * @param exitProcessOnExit whether the process is terminated after the application exits
 * @param content composable content of the window
 */
fun singleWindowApplication(
    state: WindowState = WindowState(),
    visible: Boolean = true,
    title: String = "Untitled",
    icon: Painter? = null,
    undecorated: Boolean = false,
    transparent: Boolean = false,
    resizable: Boolean = true,
    enabled: Boolean = true,
    focusable: Boolean = true,
    alwaysOnTop: Boolean = false,
    titleBar: TitleBar = TitleBar.Native,
    onPreviewKeyEvent: (KeyEvent) -> Boolean = { false },
    onKeyEvent: (KeyEvent) -> Boolean = { false },
    exitProcessOnExit: Boolean = true,
    content: @Composable FrameWindowScope.() -> Unit,
) =
    application(exitProcessOnExit) {
        Window(
            onCloseRequest = ::exitApplication,
            state = state,
            visible = visible,
            title = title,
            icon = icon,
            undecorated = undecorated,
            transparent = transparent,
            resizable = resizable,
            enabled = enabled,
            focusable = focusable,
            alwaysOnTop = alwaysOnTop,
            titleBar = titleBar,
            onPreviewKeyEvent = onPreviewKeyEvent,
            onKeyEvent = onKeyEvent,
            content = content,
        )
    }

internal fun portalColorSchemePrefersDark(value: Int): Boolean? =
    when (value) {
        1 -> true
        2 -> false
        else -> null
    }

internal fun portalAccentColor(value: Int): Color? {
    if (value and 0x01000000 == 0) return null
    return Color(0xFF000000.toInt() or (value and 0x00FFFFFF))
}

internal class NativeSystemThemeObserver(colorSchemeEventType: UInt, accentColorEventType: UInt) :
    AutoCloseable {
    private var handle =
        kld_system_theme_observer_create(colorSchemeEventType, accentColorEventType)

    val current: Boolean?
        get() = portalColorSchemePrefersDark(kld_system_theme_observer_current(handle))

    val accent: Color?
        get() = portalAccentColor(kld_system_theme_observer_accent(handle).toInt())

    override fun close() {
        val observer = handle ?: return
        handle = null
        kld_system_theme_observer_destroy(observer)
    }
}

