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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformRootForTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import kotlinx.cinterop.value
import nativedesktop.*

/** Receiver scope used by [application], [awaitApplication], and [launchApplication]. */
@Stable
interface ApplicationScope {
    /** Closes all windows created by this application and stops the application composition. */
    fun exitApplication()
}

/** Describes how a window is placed on the screen. */
enum class WindowPlacement {
    /** The window can be moved and resized by the user and does not occupy all available space. */
    Floating,

    /**
     * The window occupies the available work area, excluding system UI such as taskbars or docks.
     */
    Maximized,

    /** The window occupies the full display, including the area normally reserved for system UI. */
    Fullscreen,
}


class DialogModalityType private constructor(val name: String) {
    override fun toString(): String = name

    companion object {
        /** A non-modal dialog that does not block any application window. */
        val Modeless = DialogModalityType("Modeless")

        /** A dialog that blocks its owner window while it is visible. */
        val DocumentModal = DialogModalityType("Document")

        /** A dialog that blocks every window in the application while it is visible. */
        val ApplicationModal = DialogModalityType("Application")
    }
}

/** Constructs a [WindowPosition.Absolute] from [x] and [y] coordinates in [Dp]. */
fun WindowPosition(x: Dp, y: Dp): WindowPosition = WindowPosition.Absolute(x, y)

/** Constructs a [WindowPosition.Aligned] from [alignment]. */
fun WindowPosition(alignment: Alignment): WindowPosition = WindowPosition.Aligned(alignment)

/** Position of a window or dialog on the screen in [Dp]. */
@Immutable
sealed class WindowPosition {
    /** The horizontal position of the window in [Dp]. */
    abstract val x: Dp

    /** The vertical position of the window in [Dp]. */
    abstract val y: Dp

    /**
     * Whether this position contains absolute screen coordinates.
     *
     * This is `false` for [PlatformDefault] and [Aligned] until the window is shown.
     */
    abstract val isSpecified: Boolean

    /**
     * A platform-defined initial position.
     *
     * Once the window is shown, its state is updated with an absolute [WindowPosition].
     */
    object PlatformDefault : WindowPosition() {
        override val x = Dp.Unspecified
        override val y = Dp.Unspecified
        override val isSpecified = false

        override fun toString() = "PlatformDefault"
    }

    /** Positions a window in the current display's available work area using [alignment]. */
    @Immutable
    data class Aligned(val alignment: Alignment) : WindowPosition() {
        override val x = Dp.Unspecified
        override val y = Dp.Unspecified
        override val isSpecified = false
    }

    /** An absolute position on the current display. */
    @Immutable
    data class Absolute(override val x: Dp, override val y: Dp) : WindowPosition() {
        override val isSpecified = true
    }
}

/** A state object that can be hoisted to control and observe window attributes. */
@Stable
interface WindowState {
    /** Describes how the window is placed on the screen. */
    var placement: WindowPlacement

    /** `true` when the window is minimized. */
    var isMinimized: Boolean

    /**
     * The current position of the window.
     *
     * If [WindowPosition.isSpecified] is `false`, this is replaced with an absolute position after
     * the window is shown.
     */
    var position: WindowPosition

    /**
     * The current size of the window.
     *
     * A dimension may be [Dp.Unspecified] before the window is first measured. The state is updated
     * with the actual size once the native window is shown.
     */
    var size: DpSize
}

private class WindowStateImpl(
    placement: WindowPlacement,
    isMinimized: Boolean,
    position: WindowPosition,
    size: DpSize,
) : WindowState {
    override var placement by androidx.compose.runtime.mutableStateOf(placement)
    override var isMinimized by androidx.compose.runtime.mutableStateOf(isMinimized)
    override var position by androidx.compose.runtime.mutableStateOf(position)
    override var size by androidx.compose.runtime.mutableStateOf(size)
}

/**
 * Creates a [WindowState] that can be hoisted to control and observe a window.
 *
 * @param placement the initial value for [WindowState.placement]
 * @param isMinimized the initial value for [WindowState.isMinimized]
 * @param position the initial value for [WindowState.position]
 * @param size the initial value for [WindowState.size]
 */
fun WindowState(
    placement: WindowPlacement = WindowPlacement.Floating,
    isMinimized: Boolean = false,
    position: WindowPosition = WindowPosition.PlatformDefault,
    size: DpSize = DpSize.Unspecified,
): WindowState = WindowStateImpl(placement, isMinimized, position, size)

/**
 * Creates a [WindowState] that can be hoisted to control and observe a window.
 *
 * @param placement the initial value for [WindowState.placement]
 * @param isMinimized the initial value for [WindowState.isMinimized]
 * @param position the initial value for [WindowState.position]
 * @param width the initial width of [WindowState.size]
 * @param height the initial height of [WindowState.size]
 */
fun WindowState(
    placement: WindowPlacement = WindowPlacement.Floating,
    isMinimized: Boolean = false,
    position: WindowPosition = WindowPosition.PlatformDefault,
    width: Dp,
    height: Dp,
): WindowState = WindowState(placement, isMinimized, position, DpSize(width, height))

/**
 * Creates a [WindowState] that is remembered across compositions.
 *
 * Changes to the provided initial values do not recreate or update an existing remembered state.
 *
 * @param placement the initial value for [WindowState.placement]
 * @param isMinimized the initial value for [WindowState.isMinimized]
 * @param position the initial value for [WindowState.position]
 * @param size the initial value for [WindowState.size]
 */
@Composable
fun rememberWindowState(
    placement: WindowPlacement = WindowPlacement.Floating,
    isMinimized: Boolean = false,
    position: WindowPosition = WindowPosition.PlatformDefault,
    size: DpSize = DpSize.Unspecified,
): WindowState = remember { WindowState(placement, isMinimized, position, size) }

/**
 * Creates a [WindowState] that is remembered across compositions.
 *
 * Changes to the provided initial values do not recreate or update an existing remembered state.
 *
 * @param placement the initial value for [WindowState.placement]
 * @param isMinimized the initial value for [WindowState.isMinimized]
 * @param position the initial value for [WindowState.position]
 * @param width the initial width of [WindowState.size]
 * @param height the initial height of [WindowState.size]
 */
@Composable
fun rememberWindowState(
    placement: WindowPlacement = WindowPlacement.Floating,
    isMinimized: Boolean = false,
    position: WindowPosition = WindowPosition.PlatformDefault,
    width: Dp,
    height: Dp,
): WindowState = remember { WindowState(placement, isMinimized, position, width, height) }

/** Receiver scope used by [Window] and [DialogWindow]. */
@Stable
interface WindowScope {
    /** The native Compose window associated with this scope. */
    val window: ComposeWindow
}

/** Receiver scope used by [Window]. */
@Stable interface FrameWindowScope : WindowScope

/**
 * Native desktop window created by Compose.
 *
 * Prefer controlling ordinary window state through [WindowState]. This handle exposes additional
 * native window properties that are useful from [FrameWindowScope].
 */
open class ComposeWindow internal constructor(internal val host: NativeWindowHost) {
    /** The minimum size to which the window may be resized. */
    var minimumSize: DpSize
        get() = host.minimumSize
        set(value) {
            host.minimumSize = value
        }

    /** The maximum size to which the window may be resized. */
    var maximumSize: DpSize
        get() = host.maximumSize
        set(value) {
            host.maximumSize = value
        }

    /** The current size of the window. */
    val size: DpSize
        get() = host.state.size

    /** Whether the window is currently maximized. */
    val isMaximized: Boolean
        get() = host.isMaximized

    /** Controls how the window is placed on the screen. */
    var placement: WindowPlacement
        get() = host.state.placement
        set(value) {
            host.state.placement = value
        }

    /** Controls whether the window is minimized. */
    var isMinimized: Boolean
        get() = host.state.isMinimized
        set(value) {
            host.state.isMinimized = value
        }

    /** The current position of the window. */
    var position: WindowPosition
        get() = host.state.position
        set(value) {
            host.state.position = value
        }

    /** Minimizes the window. */
    fun minimize() = host.minimize()

    /** Maximizes the window, or restores it if it is already maximized. */
    fun toggleMaximized() = host.toggleMaximized()

    /** Requests input focus for this window. */
    fun requestFocus() {
        host.requestFocus()
    }

    /** Requests that this window close, invoking its close-request callback. */
    fun close() = host.requestClose()

    /** Installs the root listener used by Compose UI test hosts. */
    @InternalComposeUiApi
    var rootForTestListener: PlatformContext.RootForTestListener?
        get() = host.applicationRootForTestListener
        set(value) {
            host.applicationRootForTestListener = value
        }

    /** Captures the window that owns [root], cropped to [boundsInWindow]. */
    @InternalComposeUiApi
    fun captureToImage(root: PlatformRootForTest, boundsInWindow: Rect? = null): ImageBitmap =
        host.captureRootForTest(root, boundsInWindow)

    /** Runs [action] synchronously on the SDL application thread. */
    @InternalComposeUiApi fun <T> runOnUiThread(action: () -> T): T = host.runOnUiThread(action)

    /** Returns whether the caller is the SDL application thread. */
    @InternalComposeUiApi
    val isUiThread: Boolean
        get() = host.isUiThread

    /** Passive test-host query for pending composition, layout, or draw work. */
    @InternalComposeUiApi
    val hasPendingTestWork: Boolean
        get() = host.hasPendingTestWork

    internal fun updateDraggableArea(key: Any, bounds: Rect) = host.updateDraggableArea(key, bounds)

    internal fun removeDraggableArea(key: Any) = host.removeDraggableArea(key)
}

/** Native desktop dialog created by Compose. */
class ComposeDialog internal constructor(host: NativeWindowHost) : ComposeWindow(host)

/** Receiver scope used by [DialogWindow]. */
@Stable
interface DialogWindowScope : WindowScope {
    /** The [ComposeDialog] created by [DialogWindow]. */
    override val window: ComposeDialog
}

/** A state object that can be hoisted to control and observe dialog attributes. */
@Stable
interface DialogState {
    /**
     * The current position of the dialog.
     *
     * If [WindowPosition.isSpecified] is false, this is replaced with an absolute position after
     * the dialog is shown.
     */
    var position: WindowPosition

    /** The current size of the dialog. */
    var size: DpSize
}

private class DialogStateImpl(position: WindowPosition, size: DpSize) : DialogState {
    override var position by androidx.compose.runtime.mutableStateOf(position)
    override var size by androidx.compose.runtime.mutableStateOf(size)
}

/**
 * Creates a [DialogState] that can be hoisted to control and observe a dialog.
 *
 * @param position the initial value for [DialogState.position]
 * @param size the initial value for [DialogState.size]
 */
fun DialogState(
    position: WindowPosition = WindowPosition(Alignment.Center),
    size: DpSize = DpSize(400.dp, 300.dp),
): DialogState = DialogStateImpl(position, size)

/**
 * Creates a [DialogState] that can be hoisted to control and observe a dialog.
 *
 * @param position the initial value for [DialogState.position]
 * @param width the initial width of [DialogState.size]
 * @param height the initial height of [DialogState.size]
 */
fun DialogState(
    position: WindowPosition = WindowPosition(Alignment.Center),
    width: Dp = 400.dp,
    height: Dp = 300.dp,
): DialogState = DialogState(position, DpSize(width, height))

/**
 * Creates a [DialogState] that is remembered across compositions.
 *
 * Changes to the provided initial values do not recreate or update an existing remembered state.
 *
 * @param position the initial value for [DialogState.position]
 * @param size the initial value for [DialogState.size]
 */
@Composable
fun rememberDialogState(
    position: WindowPosition = WindowPosition(Alignment.Center),
    size: DpSize = DpSize(400.dp, 300.dp),
): DialogState = remember { DialogState(position, size) }

/**
 * Creates a [DialogState] that is remembered across compositions.
 *
 * Changes to the provided initial values do not recreate or update an existing remembered state.
 *
 * @param position the initial value for [DialogState.position]
 * @param width the initial width of [DialogState.size]
 * @param height the initial height of [DialogState.size]
 */
@Composable
fun rememberDialogState(
    position: WindowPosition = WindowPosition(Alignment.Center),
    width: Dp = 400.dp,
    height: Dp = 300.dp,
): DialogState = remember { DialogState(position, width, height) }

internal class DialogWindowState(private val dialogState: DialogState) : WindowState {
    override var placement: WindowPlacement
        get() = WindowPlacement.Floating
        set(_) {}

    override var isMinimized: Boolean
        get() = false
        set(_) {}

    override var position: WindowPosition
        get() = dialogState.position
        set(value) {
            dialogState.position = value
        }

    override var size: DpSize
        get() = dialogState.size
        set(value) {
            dialogState.size = value
        }
}

