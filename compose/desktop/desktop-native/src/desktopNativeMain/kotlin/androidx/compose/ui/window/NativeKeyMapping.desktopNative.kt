@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    org.jetbrains.skiko.InternalSkikoApi::class,
)

package androidx.compose.ui.window

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import kotlinx.cinterop.get
import kotlinx.cinterop.plus
import nativedesktop.*

internal const val SdlShiftMask = 0x0003
internal const val SdlCtrlMask = 0x00c0
internal const val SdlAltMask = 0x0300
internal const val SdlMetaMask = 0x0c00
private const val SdlNumLockMask = 0x1000
private const val SdlCapsLockMask = 0x2000
private const val SdlAltGraphMask = 0x4000
private const val SdlScrollLockMask = 0x8000

internal fun pointerKeyboardModifiers(modifiers: Int) =
    PointerKeyboardModifiers(
        isCtrlPressed = modifiers and SdlCtrlMask != 0,
        isMetaPressed = modifiers and SdlMetaMask != 0,
        isAltPressed = modifiers and SdlAltMask != 0,
        isShiftPressed = modifiers and SdlShiftMask != 0,
        isAltGraphPressed = modifiers and SdlAltGraphMask != 0,
        isCapsLockOn = modifiers and SdlCapsLockMask != 0,
        isScrollLockOn = modifiers and SdlScrollLockMask != 0,
        isNumLockOn = modifiers and SdlNumLockMask != 0,
    )

/** Converts Shift + a vertical mouse-wheel tick into horizontal scrolling. */
internal fun nativeMouseWheelScrollDelta(x: Float, y: Float, isShiftPressed: Boolean): Offset =
    if (isShiftPressed && x == 0f) {
        Offset(x = y, y = 0f)
    } else {
        Offset(x = x, y = y)
    }

/** Maps SDL's USB/HID scancode values to Compose's platform-independent key identities. */
internal fun composeKeyForSdlScancode(scancode: Int): Key =
    when (scancode) {
        4 -> Key.A
        5 -> Key.B
        6 -> Key.C
        7 -> Key.D
        8 -> Key.E
        9 -> Key.F
        10 -> Key.G
        11 -> Key.H
        12 -> Key.I
        13 -> Key.J
        14 -> Key.K
        15 -> Key.L
        16 -> Key.M
        17 -> Key.N
        18 -> Key.O
        19 -> Key.P
        20 -> Key.Q
        21 -> Key.R
        22 -> Key.S
        23 -> Key.T
        24 -> Key.U
        25 -> Key.V
        26 -> Key.W
        27 -> Key.X
        28 -> Key.Y
        29 -> Key.Z
        30 -> Key.One
        31 -> Key.Two
        32 -> Key.Three
        33 -> Key.Four
        34 -> Key.Five
        35 -> Key.Six
        36 -> Key.Seven
        37 -> Key.Eight
        38 -> Key.Nine
        39 -> Key.Zero
        40 -> Key.Enter
        41 -> Key.Escape
        42 -> Key.Backspace
        43 -> Key.Tab
        44 -> Key.Spacebar
        45 -> Key.Minus
        46 -> Key.Equals
        47 -> Key.LeftBracket
        48 -> Key.RightBracket
        49,
        100 -> Key.Backslash
        51 -> Key.Semicolon
        52 -> Key.Apostrophe
        53 -> Key.Grave
        54 -> Key.Comma
        55 -> Key.Period
        56 -> Key.Slash
        57 -> Key.CapsLock
        58 -> Key.F1
        59 -> Key.F2
        60 -> Key.F3
        61 -> Key.F4
        62 -> Key.F5
        63 -> Key.F6
        64 -> Key.F7
        65 -> Key.F8
        66 -> Key.F9
        67 -> Key.F10
        68 -> Key.F11
        69 -> Key.F12
        70 -> Key.PrintScreen
        71 -> Key.ScrollLock
        72 -> Key.Break
        73 -> Key.Insert
        74 -> Key.MoveHome
        75 -> Key.PageUp
        76 -> Key.Delete
        77 -> Key.MoveEnd
        78 -> Key.PageDown
        79 -> Key.DirectionRight
        80 -> Key.DirectionLeft
        81 -> Key.DirectionDown
        82 -> Key.DirectionUp
        83 -> Key.NumLock
        84 -> Key.NumPadDivide
        85 -> Key.NumPadMultiply
        86 -> Key.NumPadSubtract
        87 -> Key.NumPadAdd
        88 -> Key.NumPadEnter
        89 -> Key.NumPad1
        90 -> Key.NumPad2
        91 -> Key.NumPad3
        92 -> Key.NumPad4
        93 -> Key.NumPad5
        94 -> Key.NumPad6
        95 -> Key.NumPad7
        96 -> Key.NumPad8
        97 -> Key.NumPad9
        98 -> Key.NumPad0
        99 -> Key.NumPadDot
        101 -> Key.Menu
        103 -> Key.NumPadEquals
        123 -> Key.Cut
        124 -> Key.Copy
        125 -> Key.Paste
        127 -> Key.VolumeMute
        128 -> Key.VolumeUp
        129 -> Key.VolumeDown
        133 -> Key.NumPadComma
        224 -> Key.CtrlLeft
        225 -> Key.ShiftLeft
        226 -> Key.AltLeft
        227 -> Key.MetaLeft
        228 -> Key.CtrlRight
        229 -> Key.ShiftRight
        230 -> Key.AltRight
        231 -> Key.MetaRight
        else -> Key.Unknown
    }

internal inline fun String.forEachCodePoint(block: (Int) -> Unit) {
    var index = 0
    while (index < length) {
        val first = this[index++].code
        if (first in 0xd800..0xdbff && index < length) {
            val second = this[index].code
            if (second in 0xdc00..0xdfff) {
                index++
                block(0x10000 + ((first - 0xd800) shl 10) + (second - 0xdc00))
                continue
            }
        }
        block(first)
    }
}

internal fun runNativeInputSelfTests() {
    check(composeKeyForSdlScancode(6) == Key.C)
    check(composeKeyForSdlScancode(40) == Key.Enter)
    check(composeKeyForSdlScancode(80) == Key.DirectionLeft)
    check(composeKeyForSdlScancode(124) == Key.Copy)
    check(composeKeyForSdlScancode(Int.MAX_VALUE) == Key.Unknown)

    val codePoints = mutableListOf<Int>()
    "Aé😀".forEachCodePoint(codePoints::add)
    check(codePoints == listOf(0x41, 0xe9, 0x1f600))
    println("Native input self-test passed: SDL scancodes, shortcuts, and UTF-8 text")
}
