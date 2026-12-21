/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.window

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowPlatformFeaturesTest {
    @Test
    fun macosAutoTitleBarUsesNativeCaptionButtons() {
        val custom = TitleBar.Custom { _, _, _ -> }

        assertTrue(PlatformUsesNativeAutoCaptionButtons)
        assertTrue(usesNativeCaptionButtons(TitleBar.Auto()))
        assertFalse(usesNativeCaptionButtons(custom))
        assertFalse(usesNativeCaptionButtons(TitleBar.Native))
        assertFalse(
            showsClientFullscreenTitleBarReveal(
                drawingInsideTitleBar = true,
                titleBar = TitleBar.Auto(),
            )
        )
        assertTrue(
            showsClientFullscreenTitleBarReveal(
                drawingInsideTitleBar = true,
                titleBar = custom,
            )
        )
    }

    @Test
    fun macosRetainsResizableStyleInFullscreen() {
        assertTrue(PlatformKeepsResizableStyleInFullscreen)
        assertTrue(nativeResizeStyleEnabled(resizable = true, WindowPlacement.Floating))
        assertTrue(nativeResizeStyleEnabled(resizable = true, WindowPlacement.Maximized))
        assertTrue(nativeResizeStyleEnabled(resizable = true, WindowPlacement.Fullscreen))
        assertFalse(nativeResizeStyleEnabled(resizable = false, WindowPlacement.Fullscreen))
    }
}
