@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    org.jetbrains.skiko.InternalSkikoApi::class,
)

package androidx.compose.ui.window

import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.platform.PlatformGraphicsContext
import androidx.compose.ui.input.pointer.DesktopNativePointerIcon
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.platform.PlatformArchitectureComponentsOwner
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformDragAndDropManager
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformRootForTest
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.FinishComposingTextCommand
import androidx.compose.ui.text.input.SetComposingTextCommand
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import cnames.structs.SDL_Cursor
import cnames.structs.SDL_Window
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.coroutines.awaitCancellation
import nativedesktop.*
import sdl3.SDL_CreateSystemCursor
import sdl3.SDL_DestroyCursor
import sdl3.SDL_GetError
import sdl3.SDL_Rect
import sdl3.SDL_SetCursor
import sdl3.SDL_SetTextInputArea
import sdl3.SDL_SystemCursor

/** Receiver scope used by [application], [awaitApplication], and [launchApplication]. */
internal fun calculateContentScreenOriginInPixels(
    windowX: Int,
    windowY: Int,
    frameInsets: ClientFrameInsets,
    inputScaleX: Float,
    inputScaleY: Float,
): Offset =
    Offset((windowX + frameInsets.left) * inputScaleX, (windowY + frameInsets.top) * inputScaleY)

internal data class RenderMetrics(
    val windowWidth: Int,
    val windowHeight: Int,
    val pixelWidth: Int,
    val pixelHeight: Int,
    val surfacePixelWidth: Int,
    val surfacePixelHeight: Int,
    val frameInsets: ClientFrameInsets,
    val frameInsetsPx: ClientFrameInsets,
    val density: Float,
) {
    val inputScaleX: Float = pixelWidth.toFloat() / windowWidth.toFloat()
    val inputScaleY: Float = pixelHeight.toFloat() / windowHeight.toFloat()

    fun contentPoint(surfaceX: Int, surfaceY: Int): Offset =
        Offset(
            frameInsets.contentX(surfaceX) * inputScaleX,
            frameInsets.contentY(surfaceY) * inputScaleY,
        )
}

internal class SdlWindowInfo : WindowInfo {
    override var isWindowFocused by androidx.compose.runtime.mutableStateOf(false)
    override var keyboardModifiers by
        androidx.compose.runtime.mutableStateOf(PointerKeyboardModifiers())
    override var containerSize by androidx.compose.runtime.mutableStateOf(IntSize.Zero)
    override var containerDpSize by androidx.compose.runtime.mutableStateOf(DpSize.Zero)
}

internal class SdlRootForTestListener : PlatformContext.RootForTestListener {
    private val roots = mutableSetOf<PlatformRootForTest>()

    var externalListener: PlatformContext.RootForTestListener? = null
        set(value) {
            if (field === value) return
            field = value
            roots.forEach { value?.onRootForTestCreated(it) }
        }

    override fun onRootForTestCreated(root: PlatformRootForTest) {
        roots += root
        externalListener?.onRootForTestCreated(root)
    }

    override fun onRootForTestDisposed(root: PlatformRootForTest) {
        roots -= root
        externalListener?.onRootForTestDisposed(root)
    }

    fun contains(root: PlatformRootForTest): Boolean = root in roots
}

internal class NativeWindowInsets : PlatformWindowInsets {
    var titleBarTop by mutableIntStateOf(0)

    private val titleBar = PlatformInsets(getTop = { titleBarTop })

    override val captionBar: PlatformInsets
        get() = titleBar

    override val systemBars: PlatformInsets
        get() = titleBar
}

internal class SdlPlatformContext(
    private val accessibility: NativeAccessibility,
    private val damageTracker: FrameDamageTracker,
    private val nativePrefetchScheduler: NativePrefetchScheduler,
    private val screenSaverManager: NativeScreenSaverManager,
    private val screenOriginInPixels: () -> Offset?,
    private val requestWindowFocus: () -> Boolean,
    private val isWindowTransparentProvider: () -> Boolean,
    private val voteFrameRateCallback: (Float, Float) -> Unit,
    private val graphicsContextFactory: () -> PlatformGraphicsContext,
) : PlatformContext by PlatformContext.Empty() {
    var window: CPointer<SDL_Window>? = null
    private val testRootListener = SdlRootForTestListener()
    private val nativeWindowInsets = NativeWindowInsets()
    internal val nativeDragAndDropManager = SdlDragAndDropManager()

    override val isWindowTransparent: Boolean
        get() = isWindowTransparentProvider()

    override fun convertLocalToScreenPosition(localPosition: Offset): Offset =
        screenOriginInPixels()?.let { localPosition + it } ?: Offset.Unspecified

    override fun convertScreenToLocalPosition(positionOnScreen: Offset): Offset =
        screenOriginInPixels()?.let { positionOnScreen - it } ?: Offset.Unspecified

    override fun requestFocus(): Boolean = requestWindowFocus()

    override fun voteFrameRate(frameRate: Float, frameRateCategory: Float) {
        voteFrameRateCallback(frameRate, frameRateCategory)
    }

    private var keepScreenOnEnabled = false
    override var isKeepScreenOnEnabled: Boolean
        get() = keepScreenOnEnabled
        set(value) {
            if (keepScreenOnEnabled == value) return
            keepScreenOnEnabled = value
            screenSaverManager.setKeepScreenOn(this, value)
        }

    override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener
        get() = accessibility

    override val rootForTestListener: PlatformContext.RootForTestListener
        get() = testRootListener

    override val windowInfo = SdlWindowInfo()
    override val windowInsets: PlatformWindowInsets
        get() = nativeWindowInsets

    override val dragAndDropManager: PlatformDragAndDropManager
        get() = nativeDragAndDropManager

    override val prefetchScheduler
        get() = nativePrefetchScheduler

    fun updateTitleBarInset(top: Int) {
        nativeWindowInsets.titleBarTop = top
    }

    override fun onDrawDamage(boundsInRoot: Rect) {
        damageTracker.add(boundsInRoot)
    }

    override fun onFullDrawDamage() {
        damageTracker.requireFullFrame()
    }

    override fun createGraphicsContext(): PlatformGraphicsContext = graphicsContextFactory()

    fun ownsRootForTest(root: PlatformRootForTest): Boolean = testRootListener.contains(root)

    var externalRootForTestListener: PlatformContext.RootForTestListener?
        get() = testRootListener.externalListener
        set(value) {
            testRootListener.externalListener = value
        }

    private val windowLifecycle = NativeWindowLifecycle()
    override val architectureComponentsOwner: PlatformArchitectureComponentsOwner
        get() = windowLifecycle.owner

    private val cursors = mutableMapOf<SDL_SystemCursor, CPointer<SDL_Cursor>>()
    private var currentSystemCursor = SDL_SystemCursor.SDL_SYSTEM_CURSOR_DEFAULT
    private var textInputRequest: PlatformTextInputMethodRequest? = null

    override fun setPointerIcon(pointerIcon: PointerIcon) {
        val systemCursor =
            when (pointerIcon) {
                PointerIcon.Crosshair -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_CROSSHAIR
                PointerIcon.Text -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_TEXT
                PointerIcon.Hand -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_POINTER
                is DesktopNativePointerIcon ->
                    when (pointerIcon.name) {
                        "ew-resize", "col-resize" -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_EW_RESIZE
                        "ns-resize", "row-resize" -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_NS_RESIZE
                        "nwse-resize" -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_NWSE_RESIZE
                        "nesw-resize" -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_NESW_RESIZE
                        "move", "all-scroll" -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_MOVE
                        "not-allowed" -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_NOT_ALLOWED
                        "wait" -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_WAIT
                        "progress" -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_PROGRESS
                        "crosshair" -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_CROSSHAIR
                        "text" -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_TEXT
                        "pointer", "hand" -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_POINTER
                        else -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_DEFAULT
                    }
                else -> SDL_SystemCursor.SDL_SYSTEM_CURSOR_DEFAULT
            }
        currentSystemCursor = systemCursor
        applySystemCursor(systemCursor)
    }

    fun reapplyPointerIcon() {
        applySystemCursor(currentSystemCursor)
    }

    private fun applySystemCursor(systemCursor: SDL_SystemCursor) {
        val cursor =
            cursors.getOrPut(systemCursor) {
                SDL_CreateSystemCursor(systemCursor)
                    ?: error("Could not create cursor: ${SDL_GetError()?.toKString()}")
            }
        SDL_SetCursor(cursor)
    }

    override suspend fun startInputMethod(request: PlatformTextInputMethodRequest): Nothing {
        textInputRequest = request
        try {
            awaitCancellation()
        } finally {
            if (textInputRequest === request) textInputRequest = null
        }
    }

    fun commitText(text: String): Boolean {
        val request = textInputRequest ?: return false
        request.onEditCommand(listOf(CommitTextCommand(text, 1)))
        return true
    }

    fun updateComposingText(text: String): Boolean {
        val request = textInputRequest ?: return false
        request.onEditCommand(
            listOf(
                if (text.isEmpty()) {
                    FinishComposingTextCommand()
                } else {
                    SetComposingTextCommand(text, 1)
                }
            )
        )
        return true
    }

    fun updateTextInputRect(metrics: RenderMetrics) {
        val focused = runCatching { textInputRequest?.focusedRectInRoot?.invoke() }.getOrNull() ?: return
        memScoped {
            val rect = alloc<SDL_Rect>()
            rect.x = metrics.frameInsets.left + (focused.left / metrics.inputScaleX).roundToInt()
            rect.y = metrics.frameInsets.top + (focused.top / metrics.inputScaleY).roundToInt()
            rect.w = (focused.width / metrics.inputScaleX).roundToInt().coerceAtLeast(1)
            rect.h = (focused.height / metrics.inputScaleY).roundToInt().coerceAtLeast(1)
            window?.let { SDL_SetTextInputArea(it, rect.ptr, 0) }
        }
    }

    fun updateLifecycle(isVisible: Boolean, isMinimized: Boolean) {
        windowLifecycle.update(
            isVisible = isVisible,
            isMinimized = isMinimized,
            isFocused = windowInfo.isWindowFocused,
        )
    }

    fun close() {
        screenSaverManager.release(this)
        keepScreenOnEnabled = false
        windowLifecycle.destroy()
        cursors.values.forEach(::SDL_DestroyCursor)
        cursors.clear()
    }
}

internal class FrameDamageTracker {
    private companion object {
        // Covers antialiasing fringes and fractional transforms at the edge of reported bounds.
        const val AntialiasPadding = 2f
    }

    private var pending: Rect? = null
    private var fullFrameRequired = false

    fun add(bounds: Rect) {
        if (fullFrameRequired || !bounds.isFinite || bounds.isEmpty) return
        // Draw nodes report their own visual outsets. The host adds only a small physical-pixel
        // fringe for antialiasing and fractional transforms.
        val expanded = bounds.inflate(AntialiasPadding)
        val current = pending
        pending =
            if (current == null) {
                expanded
            } else {
                Rect(
                    min(current.left, expanded.left),
                    min(current.top, expanded.top),
                    max(current.right, expanded.right),
                    max(current.bottom, expanded.bottom),
                )
            }
    }

    fun requireFullFrame() {
        pending = null
        fullFrameRequired = true
    }

    fun clear() {
        pending = null
        fullFrameRequired = false
    }

    fun takeFullFrameRequest(): Boolean {
        if (!fullFrameRequired) return false
        fullFrameRequired = false
        pending = null
        return true
    }

    fun take(width: Int, height: Int): FrameDamage? {
        val bounds = pending ?: return null
        pending = null
        val clipped = bounds.intersect(Rect(0f, 0f, width.toFloat(), height.toFloat()))
        if (clipped.isEmpty) return null
        val left = floor(clipped.left).toInt().coerceIn(0, width)
        val top = floor(clipped.top).toInt().coerceIn(0, height)
        val right = ceil(clipped.right).toInt().coerceIn(left, width)
        val bottom = ceil(clipped.bottom).toInt().coerceIn(top, height)
        if (left >= right || top >= bottom) return null
        return FrameDamage(left, top, right - left, bottom - top)
    }
}

internal data class FrameDamage(val x: Int, val y: Int, val width: Int, val height: Int) {
    val pixelCount: Int
        get() = width * height

    val rect: Rect
        get() = Rect(x.toFloat(), y.toFloat(), (x + width).toFloat(), (y + height).toFloat())
}


internal fun RenderMetrics.description(): String =
    "SDL density $density " +
        "(${(pixelWidth / density).toInt()}x${(pixelHeight / density).toInt()} dp, " +
        "${pixelWidth}x${pixelHeight} px)"

