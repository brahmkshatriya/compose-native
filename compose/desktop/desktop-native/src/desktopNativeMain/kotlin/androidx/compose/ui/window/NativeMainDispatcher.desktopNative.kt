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

import kotlin.coroutines.CoroutineContext
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable

internal class NativeHostMainDispatcher(
    private val isHostThread: () -> Boolean,
    private val dispatchToHost: (() -> Unit) -> Unit,
    private val invokeImmediately: Boolean = false,
) : MainCoroutineDispatcher() {
    override val immediate: MainCoroutineDispatcher by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (invokeImmediately) this
        else NativeHostMainDispatcher(
            isHostThread = isHostThread,
            dispatchToHost = dispatchToHost,
            invokeImmediately = true,
        )
    }

    override fun isDispatchNeeded(context: CoroutineContext): Boolean =
        !(invokeImmediately && isHostThread())

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatchToHost { block.run() }
    }

    override fun toString(): String =
        if (invokeImmediately) "Dispatchers.Main.immediate" else "Dispatchers.Main"
}

private class NativeDesktopMainDispatcher(
    private val fallback: MainCoroutineDispatcher,
) : MainCoroutineDispatcher() {
    private val active = atomic<MainCoroutineDispatcher?>(null)

    private val current: MainCoroutineDispatcher
        get() = active.value ?: fallback

    private val immediateDispatcher = ImmediateDispatcher()

    override val immediate: MainCoroutineDispatcher
        get() = if (active.value != null) immediateDispatcher else fallback.immediate

    override fun isDispatchNeeded(context: CoroutineContext): Boolean =
        current.isDispatchNeeded(context)

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        current.dispatch(context, block)
    }

    @OptIn(InternalCoroutinesApi::class)
    override fun dispatchYield(context: CoroutineContext, block: Runnable) {
        current.dispatchYield(context, block)
    }

    fun swap(dispatcher: MainCoroutineDispatcher?): MainCoroutineDispatcher? =
        active.getAndSet(dispatcher)

    override fun toString(): String = active.value?.toString() ?: fallback.toString()

    private inner class ImmediateDispatcher : MainCoroutineDispatcher() {
        override val immediate: MainCoroutineDispatcher
            get() = this

        override fun isDispatchNeeded(context: CoroutineContext): Boolean =
            current.immediate.isDispatchNeeded(context)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            current.immediate.dispatch(context, block)
        }

        @OptIn(InternalCoroutinesApi::class)
        override fun dispatchYield(context: CoroutineContext, block: Runnable) {
            current.immediate.dispatchYield(context, block)
        }

        override fun toString(): String =
            active.value?.immediate?.toString() ?: "Dispatchers.Main.immediate"
    }
}

internal object NativeDesktopMainDispatcherInstaller {
    private val lock = SynchronizedObject()
    private val installedBridge = atomic<NativeDesktopMainDispatcher?>(null)

    fun install(dispatcher: MainCoroutineDispatcher): () -> Unit {
        val bridge = ensureBridgeInstalled() ?: return {}
        val previous = bridge.swap(dispatcher)
        val restored = atomic(false)
        return {
            if (restored.compareAndSet(expect = false, update = true)) {
                bridge.swap(previous)
            }
        }
    }

    @Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
    private fun ensureBridgeInstalled(): NativeDesktopMainDispatcher? =
        synchronized(lock) {
            installedBridge.value?.let { existing ->
                return@synchronized if (Dispatchers.Main === existing) existing else null
            }
            val currentMain = Dispatchers.Main
            if (currentMain is NativeDesktopMainDispatcher) {
                installedBridge.value = currentMain
                return@synchronized currentMain
            }
            // Respect Dispatchers.setMain(...) when tests install TestMainDispatcher.
            if (currentMain::class.simpleName == "TestMainDispatcher") {
                return@synchronized null
            }
            val bridge = NativeDesktopMainDispatcher(fallback = currentMain)
            Dispatchers.injectMain(bridge)
            installedBridge.value = bridge
            bridge
        }
}
