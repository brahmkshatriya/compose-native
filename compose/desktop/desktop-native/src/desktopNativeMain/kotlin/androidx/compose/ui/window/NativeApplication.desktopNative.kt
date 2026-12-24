@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    org.jetbrains.skiko.InternalSkikoApi::class,
)

package androidx.compose.ui.window

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ProvideSystemTheme
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.LocalPlatformAccentColor
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformRootForTest
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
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
import sdl3.SDL_EVENT_QUIT
import sdl3.SDL_EVENT_WINDOW_EXPOSED
import sdl3.SDL_Event
import sdl3.SDL_GetError
import sdl3.SDL_GetPerformanceCounter
import sdl3.SDL_GetPerformanceFrequency
import sdl3.SDL_PollEvent
import sdl3.SDL_PushEvent
import sdl3.SDL_RegisterEvents
import sdl3.SDL_WaitEventTimeout

/** Receiver scope used by [application], [awaitApplication], and [launchApplication]. */
internal class NativeApplication : ApplicationScope {
    private companion object {
        const val IdleWaitTimeoutMillis = 50
        const val MaximumConfiguredFramesPerSecond = 240
    }

    @OptIn(ObsoleteWorkersApi::class) private val hostWorkerId = Worker.current.id
    private val windows = mutableListOf<NativeWindowHost>()
    private var testRootListener: PlatformContext.RootForTestListener? = null
    private val running = atomic(true)
    private val closed = atomic(false)
    private val frameRequested = atomic(true)
    private val hostWakeRequested = atomic(false)
    private val applicationLayoutDirty = atomic(true)
    var frameDispatchInProgress = false
        private set

    private val performanceFrequency = SDL_GetPerformanceFrequency().coerceAtLeast(1uL)
    private val performanceStart = SDL_GetPerformanceCounter()
    private val configuredMaximumFramesPerSecond =
        nativeGetEnvironmentVariable("KTNATIVE_MAX_FPS")
            ?.toIntOrNull()
            ?.coerceIn(1, MaximumConfiguredFramesPerSecond)
    internal val frameRateManager =
        NativeFrameRateManager(
            performanceFrequency = performanceFrequency,
            configuredMaximumFramesPerSecond = configuredMaximumFramesPerSecond,
        )
    private var fallbackFramePacerFps = 0
    private var fallbackFramePacer: NativeFramePacer? = null
    private var unpresentedFramePacingActive = false
    private var waitingForEvent = false
    internal val prefetchScheduler =
        NativePrefetchScheduler(
            currentTimeNanos = ::currentTimeNanos,
            requestHostWork = ::requestFrame,
        )
    internal val screenSaverManager = NativeScreenSaverManager()
    private class HostTask(
        val run: () -> Unit,
        val onCancel: ((Throwable) -> Unit)? = null,
    )

    private val hostTaskLock = SynchronizedObject()
    private val hostTasks = ArrayDeque<HostTask>()
    private var eventWatchReference: StableRef<NativeApplication>? = null
    private var eventWatchHandle: COpaquePointer? = null
    private var wakeEventType: UInt = 0u
    private var systemThemeEventType: UInt = 0u
    private var systemAccentEventType: UInt = 0u
    private var systemThemeObserver: NativeSystemThemeObserver? = null
    internal val systemDarkThemeState = mutableStateOf<Boolean?>(null)
    internal val systemAccentColorState = mutableStateOf<Color?>(null)

    internal val mainDispatcher =
        NativeHostMainDispatcher(
            isHostThread = ::isHostThread,
            dispatchToHost = ::dispatchToHost,
        )

    // FrameRecomposer and SnapshotStateObserver must run on the SDL host thread.
    // Unconfined can resume state collectors directly on an audio/background
    // worker, then run layout and graphics-layer observation on that worker.
    // The next SDL frame on the host thread would then crash with the
    // SnapshotStateObserver multi-threaded access exception.
    val frameRecomposer =
        FrameRecomposer(
            coroutineContext = mainDispatcher,
            invalidate = ::requestFrame,
        )

    init {
        try {
            wakeEventType =
                SDL_RegisterEvents(1).also { eventType ->
                    check(eventType != 0u) {
                        "Could not register the Compose SDL wake event: ${SDL_GetError()?.toKString()}"
                    }
                }
            systemThemeEventType =
                SDL_RegisterEvents(1).also { eventType ->
                    check(eventType != 0u) {
                        "Could not register the Compose system-theme event: ${SDL_GetError()?.toKString()}"
                    }
                }
            systemAccentEventType =
                SDL_RegisterEvents(1).also { eventType ->
                    check(eventType != 0u) {
                        "Could not register the Compose system-accent event: ${SDL_GetError()?.toKString()}"
                    }
                }
            val observer = NativeSystemThemeObserver(systemThemeEventType, systemAccentEventType)
            systemThemeObserver = observer
            systemDarkThemeState.value = observer.current
            systemAccentColorState.value = observer.accent
            NativeDesktopIntegration.updateSystemTheme(systemDarkThemeState.value)
            val reference = StableRef.create(this)
            eventWatchReference = reference
            eventWatchHandle =
                checkNotNull(
                    kgl_event_watch_add(NativeApplicationEventWatch, reference.asCPointer())
                ) {
                    "Could not register the SDL live-resize event watch"
                }
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    override fun exitApplication() {
        running.value = false
        requestFrame()
    }

    fun close() {
        closeHostTasks()
        prefetchScheduler.dispose()
        screenSaverManager.close()
        eventWatchHandle?.let(::kgl_event_watch_remove)
        eventWatchHandle = null
        eventWatchReference?.dispose()
        eventWatchReference = null
        systemThemeObserver?.close()
        systemThemeObserver = null
        frameRecomposer.close()
        NativeDesktopIntegration.updateSystemTheme(null)
    }

    fun add(window: NativeWindowHost) {
        window.rootForTestListener = testRootListener
        windows += window
        requestFrame()
    }

    fun remove(window: NativeWindowHost) {
        windows.remove(window)
        window.close()
        requestFrame()
    }

    var rootForTestListener: PlatformContext.RootForTestListener?
        get() = testRootListener
        set(value) {
            if (testRootListener === value) return
            testRootListener = value
            windows.forEach { it.rootForTestListener = value }
        }

    fun captureRootForTest(root: PlatformRootForTest, boundsInWindow: Rect?): ImageBitmap {
        val window =
            windows.firstOrNull { it.ownsRootForTest(root) }
                ?: error("The requested Compose test root is not attached to an SDL window")
        return window.captureCurrentFrame(boundsInWindow)
    }

    private fun pushWakeEvent() {
        if (closed.value) return
        memScoped {
            val event = alloc<SDL_Event>()
            event.type = wakeEventType
            SDL_PushEvent(event.ptr)
        }
    }

    fun requestFrame() {
        if (closed.value) return
        if (!frameRequested.compareAndSet(expect = false, update = true)) return
        if (!isHostThread() || waitingForEvent) pushWakeEvent()
    }

    private fun displayFallbackPacer(): NativeFramePacer {
        val targetFps =
            windows
                .maxOfOrNull { it.displayRefreshRate() }
                ?.roundToInt()
                ?.coerceIn(1, MaximumConfiguredFramesPerSecond) ?: 60
        val existing = fallbackFramePacer
        if (existing != null && fallbackFramePacerFps == targetFps) return existing
        fallbackFramePacerFps = targetFps
        return NativeFramePacer(performanceFrequency, targetFps).also { fallbackFramePacer = it }
    }

    private fun effectiveFrameDelayMillis(
        now: ULong,
        applicationScene: androidx.compose.ui.scene.ComposeScene,
    ): Int {
        val explicitDelay = frameRateManager.delayMillis(now)
        if (explicitDelay > 0 || frameRateManager.currentFramesPerSecond != null) {
            return explicitDelay
        }
        if (!unpresentedFramePacingActive) return 0
        val hasUrgentRenderWork =
            applicationLayoutDirty.value ||
                applicationScene.hasPendingMeasureOrLayout ||
                windows.any { it.hasPendingRender }
        if (hasUrgentRenderWork) {
            unpresentedFramePacingActive = false
            return 0
        }
        return displayFallbackPacer().delayMillis(now)
    }

    private fun currentTimeNanos(counter: ULong = SDL_GetPerformanceCounter()): Long {
        val elapsed = counter - performanceStart
        return (elapsed.toDouble() * 1_000_000_000.0 / performanceFrequency.toDouble()).toLong()
    }

    fun performFrame(counter: ULong = SDL_GetPerformanceCounter()) {
        frameDispatchInProgress = true
        try {
            frameRecomposer.performFrame(currentTimeNanos(counter))
        } finally {
            frameDispatchInProgress = false
        }
    }

    fun dispatchToHost(block: () -> Unit) {
        val enqueued =
            synchronized(hostTaskLock) {
                if (closed.value) {
                    false
                } else {
                    hostTasks.addLast(HostTask(run = block))
                    true
                }
            }
        if (!enqueued) return
        if (hostWakeRequested.compareAndSet(expect = false, update = true)) {
            if (!isHostThread() || waitingForEvent) pushWakeEvent()
        }
        requestFrame()
    }

    @OptIn(ObsoleteWorkersApi::class)
    fun isHostThread(): Boolean = Worker.current.id == hostWorkerId

    fun <T> dispatchToHostBlocking(block: () -> T): T {
        if (closed.value) throw IllegalStateException("NativeApplication is closed")
        if (isHostThread()) return block()
        val result = BlockingHostTaskResult<T>()
        val task = createBlockingHostTask(result, block)
        val enqueued =
            synchronized(hostTaskLock) {
                if (closed.value) {
                    false
                } else {
                    hostTasks.addLast(task)
                    true
                }
            }
        if (!enqueued) throw IllegalStateException("NativeApplication is closed")
        if (hostWakeRequested.compareAndSet(expect = false, update = true)) {
            pushWakeEvent()
        }
        requestFrame()
        while (!result.completed.value) nativeSleepMicroseconds(1_000u)
        result.failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result.value as T
    }

    private fun <T> createBlockingHostTask(
        result: BlockingHostTaskResult<T>,
        block: () -> T,
    ): HostTask =
        HostTask(
            run = {
                try {
                    result.value = block()
                } catch (failure: Throwable) {
                    result.failure = failure
                } finally {
                    result.completed.value = true
                }
            },
            onCancel = { failure ->
                result.failure = failure
                result.completed.value = true
            },
        )

    fun hasPendingTestWork(host: NativeWindowHost): Boolean =
        frameRecomposer.hasPendingWork() || applicationLayoutDirty.value || host.hasPendingHostWork

    private fun hasHostTasks(): Boolean =
        synchronized(hostTaskLock) { !closed.value && hostTasks.isNotEmpty() }

    private fun drainHostTasks() {
        hostWakeRequested.value = false
        while (true) {
            val task =
                synchronized(hostTaskLock) {
                    if (closed.value || hostTasks.isEmpty()) null else hostTasks.removeFirst()
                } ?: return
            task.run()
        }
    }

    private fun closeHostTasks() {
        val pending = mutableListOf<HostTask>()
        synchronized(hostTaskLock) {
            closed.value = true
            hostWakeRequested.value = false
            while (hostTasks.isNotEmpty()) {
                pending += hostTasks.removeFirst()
            }
        }
        val failure = IllegalStateException("NativeApplication is closed")
        pending.forEach { task -> task.onCancel?.invoke(failure) }
    }

    private fun requestApplicationLayout() {
        applicationLayoutDirty.value = true
        requestFrame()
    }

    private fun hasImmediateWork(
        applicationScene: androidx.compose.ui.scene.ComposeScene
    ): Boolean =
        frameRequested.value ||
            hasHostTasks() ||
            frameRecomposer.hasPendingWork() ||
            applicationLayoutDirty.value ||
            applicationScene.hasPendingMeasureOrLayout ||
            windows.any { it.hasPendingRender } ||
            prefetchScheduler.hasWorkScheduled

    internal fun handleWatchedEvent(event: CPointer<SDL_Event>) {
        if (!isHostThread()) return
        val value = event.pointed
        if (value.type != SDL_EVENT_WINDOW_EXPOSED.toUInt()) return
        val target = windows.firstOrNull { it.owns(value) } ?: return
        // On Windows/macOS live resize can block inside SDL_PollEvent, requiring synchronous
        // exposed-frame drawing. On Linux the event loop stays live, so defer drawing until
        // queued MAXIMIZED/RESTORED/RESIZED events are drained and composition has advanced.
        if (IsLinuxHost) {
            target.scheduleExposedRender()
        } else {
            target.renderExposedFrame(0, 0)
        }
    }

    private fun dispatchSdlEvent(event: SDL_Event) {
        if (event.type == wakeEventType) return
        if (event.type == systemThemeEventType) {
            val next = portalColorSchemePrefersDark(event.user.code)
            if (systemDarkThemeState.value != next) systemDarkThemeState.value = next
            NativeDesktopIntegration.updateSystemTheme(next)
            requestFrame()
            return
        }
        if (event.type == systemAccentEventType) {
            val next = portalAccentColor(event.user.code)
            if (systemAccentColorState.value != next) systemAccentColorState.value = next
            requestFrame()
            return
        }
        if (event.type == SDL_EVENT_QUIT.toUInt()) {
            windows.toList().forEach { it.requestClose() }
            return
        }
        val target = windows.firstOrNull { it.owns(event) } ?: return
        if (event.isUserInputEvent()) {
            val blocker = windows.asReversed().firstOrNull { it.blocksInputTo(target) }
            if (blocker != null) {
                blocker.requestFocus()
                return
            }
        }
        target.handle(event)
    }

    fun run(content: @Composable ApplicationScope.() -> Unit) {
        val applicationScene =
            CanvasLayersComposeScene(
                frameRecomposer = frameRecomposer,
                density = Density(1f),
                size = IntSize(1, 1),
                platformContext = PlatformContext.Empty(),
                invalidateLayout = ::requestApplicationLayout,
                invalidateDraw = ::requestFrame,
            )
        try {
            applicationScene.setContent {
                ProvideSystemTheme(systemDarkThemeState.value) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalPlatformAccentColor provides systemAccentColorState.value,
                        LocalNativeApplication provides this,
                    ) {
                        content(this@NativeApplication)
                    }
                }
            }

            var composed = false
            memScoped {
                val event = alloc<SDL_Event>()
                while (running.value) {
                    if (stepEventLoop(applicationScene, event, composed)) composed = true
                }
            }
        } finally {
            teardownApplication(applicationScene)
        }
    }

    private fun teardownApplication(applicationScene: androidx.compose.ui.scene.ComposeScene) {
        val cleanupSteps =
            listOf<() -> Unit>(
                ::closeHostTasks,
                { applicationScene.close() },
                { windows.toList().forEach(::remove) },
                { NativeTrayRegistry.closeAll() },
                { frameRecomposer.close() },
                ::closeHostTasks,
            )
        var firstError: Throwable? = null
        for (step in cleanupSteps) {
            try {
                step()
            } catch (failure: Throwable) {
                if (firstError == null) firstError = failure else firstError.addSuppressed(failure)
            }
        }
        firstError?.let { throw it }
    }

    private fun stepEventLoop(
        applicationScene: androidx.compose.ui.scene.ComposeScene,
        event: SDL_Event,
        alreadyComposed: Boolean,
    ): Boolean {
        val immediateWork = hasImmediateWork(applicationScene)
        val frameDelay =
            if (immediateWork) {
                effectiveFrameDelayMillis(SDL_GetPerformanceCounter(), applicationScene)
            } else {
                0
            }
        val timeout =
            when {
                hasHostTasks() -> 0
                !immediateWork -> IdleWaitTimeoutMillis
                frameDelay > 0 -> frameDelay
                else -> 0
            }
        waitingForEvent = true
        val receivedEvent =
            try {
                SDL_WaitEventTimeout(event.ptr, timeout)
            } finally {
                waitingForEvent = false
            }
        if (receivedEvent) dispatchSdlEvent(event)
        while (SDL_PollEvent(event.ptr)) dispatchSdlEvent(event)

        drainHostTasks()
        NativeDesktopIntegration.pollEvents()
        NativeTrayRegistry.poll()
        if (!running.value) return false
        if (NativeDesktopIntegration.pollAccessibility()) {
            windows.toList().forEach { it.onAccessibilityBusConnected() }
        } else {
            windows.toList().forEach { it.flushPendingAccessibility() }
        }

        if (
            hasImmediateWork(applicationScene) &&
                effectiveFrameDelayMillis(SDL_GetPerformanceCounter(), applicationScene) > 0
        ) {
            return false
        }

        var composed = alreadyComposed
        val requested = frameRequested.getAndSet(false)
        windows.toList().forEach { it.syncMetricsBeforeFrame() }
        val recomposerPending = frameRecomposer.hasPendingWork()
        val layoutPending =
            applicationLayoutDirty.value || applicationScene.hasPendingMeasureOrLayout
        val windowPending = windows.any { it.hasPendingRender }
        if (requested || recomposerPending || layoutPending || windowPending) {
            val counter = SDL_GetPerformanceCounter()
            frameRateManager.onFrameStarted(counter)
            displayFallbackPacer().onFrameStarted(counter)
            if (recomposerPending) performFrame(counter)
            if (!running.value) return false
            if (
                applicationLayoutDirty.getAndSet(false) ||
                    applicationScene.hasPendingMeasureOrLayout
            ) {
                applicationScene.measureAndLayout()
            }
            composed = true
            var presentedAnyWindow = false
            windows.toList().filter { it.hasPendingRender }.forEach {
                if (it.render()) presentedAnyWindow = true
            }
            unpresentedFramePacingActive = !presentedAnyWindow
            frameRateManager.applyPendingVote()
        }

        if (
            prefetchScheduler.hasWorkScheduled &&
                !hasHostTasks() &&
                !frameRecomposer.hasPendingWork() &&
                !applicationLayoutDirty.value &&
                !applicationScene.hasPendingMeasureOrLayout &&
                windows.none { it.hasPendingRender }
        ) {
            prefetchScheduler.executePending()
        }

        if (composed && windows.isEmpty() && !NativeTrayRegistry.hasRegistrations) {
            running.value = false
        }
        if (hasImmediateWork(applicationScene)) requestFrame()
        return composed
    }
}

internal val NativeApplicationEventWatch =
    staticCFunction { data: COpaquePointer?, event: COpaquePointer? ->
        if (data != null && event != null) {
            data.asStableRef<NativeApplication>().get().handleWatchedEvent(event.reinterpret())
        }
        1
    }

private class BlockingHostTaskResult<T> {
    val completed = atomic(false)
    var value: T? = null
    var failure: Throwable? = null
}

