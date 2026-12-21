/*
 * Copyright 2024 The Android Open Source Project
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

package androidx.compose.ui.scene

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.SkikoComposeTestBase
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.WindowInfoImpl
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.platformInteropHitTestTarget
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.Surface

class CanvasLayersComposeSceneTest : SkikoComposeTestBase() {

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun composePointerTargetWinsOverPlatformInteropTarget() =
        runTest(StandardTestDispatcher()) {
            val frameRecomposer = FrameRecomposer(coroutineContext)
            val interopTarget = Any()
            CanvasLayersComposeScene(frameRecomposer = frameRecomposer, size = IntSize(100, 100))
                .use { scene ->
                    scene.setContent {
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.size(100.dp).platformInteropHitTestTarget(interopTarget))
                            Box(Modifier.size(50.dp).pointerInput(Unit) {})
                        }
                    }

                    scene.measureAndLayout()

                    assertEquals(null, scene.hitTestInteropTarget(Offset(25f, 25f)))
                    assertEquals(interopTarget, scene.hitTestInteropTarget(Offset(75f, 75f)))
                }
            frameRecomposer.close()
        }

    @Test
    fun sceneSizeChangeTriggersInvalidation() =
        runTest(StandardTestDispatcher()) {
            var invalidationCount = 0
            val frameRecomposer = FrameRecomposer(coroutineContext)
            CanvasLayersComposeScene(
                    frameRecomposer = frameRecomposer,
                    size = IntSize(100, 100),
                    invalidateLayout = { invalidationCount++ },
                    invalidateDraw = { invalidationCount++ },
                )
                .use { scene ->
                    scene.setContent { Box(Modifier.fillMaxSize()) }

                    assertEquals(2, invalidationCount)
                    scene.size = IntSize(120, 120)
                    assertEquals(4, invalidationCount)
                }
            frameRecomposer.close()
        }

    @Test
    fun cancelClickForGestureOwner() =
        runTest(StandardTestDispatcher()) {
            var rootCancelled = false
            var popupCancelled = false
            val frameRecomposer = FrameRecomposer(coroutineContext)
            CanvasLayersComposeScene(frameRecomposer = frameRecomposer, size = IntSize(100, 100))
                .use { scene ->
                    scene.setContent {
                        Box(modifier = Modifier.fillMaxSize().onCancel { rootCancelled = true })

                        Dialog(onDismissRequest = {}, properties = DialogProperties()) {
                            Box(
                                modifier = Modifier.fillMaxSize().onCancel { popupCancelled = true }
                            )
                        }
                    }

                    scene.sendPointerEvent(PointerEventType.Press, Offset(10f, 10f))
                    scene.cancelPointerInput()

                    assertFalse(rootCancelled)
                    assertTrue(popupCancelled)
                }
            frameRecomposer.close()
        }

    @Test
    fun detachingLayerRequestsDrawPass() =
        runTest(StandardTestDispatcher()) {
            var drawInvalidations = 0
            var layer: ComposeSceneLayer? = null
            val frameRecomposer = FrameRecomposer(coroutineContext)
            val surface = Surface.makeRasterN32Premul(100, 100)
            CanvasLayersComposeScene(
                    frameRecomposer = frameRecomposer,
                    size = IntSize(100, 100),
                    invalidateDraw = { drawInvalidations++ },
                )
                .use { scene ->
                    scene.setContent {
                        Box(Modifier.fillMaxSize())
                        layer = rememberComposeSceneLayer(focusable = true)
                    }

                    // Settle measure/layout/draw so every owner's pending-draw flag is cleared;
                    // otherwise
                    // the close below would invalidate simply because an owner was still dirty.
                    scene.measureAndLayout()
                    scene.draw(surface.canvas.asComposeCanvas())
                    assertFalse(scene.hasPendingMeasureOrLayout)
                    assertFalse(scene.hasPendingDraw)

                    val drawInvalidationsBeforeClose = drawInvalidations
                    layer!!.close()

                    assertTrue(scene.hasPendingMeasureOrLayout)
                    assertTrue(scene.hasPendingDraw)
                    assertTrue(
                        drawInvalidations > drawInvalidationsBeforeClose,
                        "Detaching a layer must request a draw pass to repaint the scene without it",
                    )
                }
            frameRecomposer.close()
        }

    @Test
    fun disposedLayersAreIgnoredInMeasureAndLayout() =
        runTest(StandardTestDispatcher()) {
            val frameRecomposer = FrameRecomposer(coroutineContext)
            val surface = Surface.makeRasterN32Premul(100, 100)
            CanvasLayersComposeScene(frameRecomposer = frameRecomposer, size = IntSize(100, 100))
                .use { scene ->
                    scene.setContent {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            if (constraints.maxWidth > 50) {
                                Popup { Box(Modifier.size(10.dp)) }
                            }
                        }
                    }

                    scene.measureAndLayout()
                    scene.draw(surface.canvas.asComposeCanvas())

                    scene.size =
                        IntSize(49, 49) // Cause `BoxWithConstraints` content to be recomposed

                    scene.measureAndLayout()
                    scene.draw(surface.canvas.asComposeCanvas())
                }
            frameRecomposer.close()
        }

    @Test
    fun focusablePopupUpdatesWindowFocusState() =
        runTest(StandardTestDispatcher()) {
            val frameRecomposer = FrameRecomposer(coroutineContext)
            var showPopup by mutableStateOf(false)
            lateinit var mainWindowInfo: WindowInfo
            lateinit var popupWindowInfo: WindowInfo
            val platformContext =
                PlatformContext.Empty().also {
                    (it.windowInfo as WindowInfoImpl).isWindowFocused = true
                }
            CanvasLayersComposeScene(
                    frameRecomposer = frameRecomposer,
                    size = IntSize(100, 100),
                    platformContext = platformContext,
                )
                .use { scene ->
                    scene.setContent {
                        mainWindowInfo = LocalWindowInfo.current
                        if (showPopup) {
                            Popup(properties = PopupProperties(focusable = true)) {
                                popupWindowInfo = LocalWindowInfo.current
                            }
                        }
                    }

                    scene.measureAndLayout()
                    assertTrue(mainWindowInfo.isWindowFocused)

                    showPopup = true
                    frameRecomposer.performFrame(1)
                    scene.measureAndLayout()
                    assertFalse(mainWindowInfo.isWindowFocused)
                    assertTrue(popupWindowInfo.isWindowFocused)

                    showPopup = false
                    frameRecomposer.performFrame(2)
                    scene.measureAndLayout()
                    assertTrue(mainWindowInfo.isWindowFocused)
                }
            frameRecomposer.close()
        }
}
