package androidx.compose.ui.input.pointer

/**
 * Named system cursor [PointerIcon] for Compose Desktop Native (SDL3).
 * Supports CSS/standard names such as `"ew-resize"`, `"col-resize"`, `"ns-resize"`,
 * `"nwse-resize"`, `"nesw-resize"`, `"move"`, `"not-allowed"`, `"wait"`, `"progress"`,
 * `"crosshair"`, `"text"`, `"pointer"`, and `"default"`.
 */
public data class DesktopNativePointerIcon(val name: String) : PointerIcon

/**
 * Creates a [PointerIcon] backed by an SDL3 system cursor matching [name].
 */
public fun PointerIcon(name: String): PointerIcon = DesktopNativePointerIcon(name)
