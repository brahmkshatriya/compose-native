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

import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import platform.posix.usleep

class NativeMainDispatcherTest {

    @OptIn(ObsoleteWorkersApi::class, ExperimentalCoroutinesApi::class)
    @Test
    fun installsMainAndImmediateAndRestoresOnClose() {
        val hostWorkerId = Worker.current.id
        val lock = SynchronizedObject()
        val tasks = ArrayDeque<() -> Unit>()
        val dispatchedCount = atomic(0)

        fun isHostThread(): Boolean = Worker.current.id == hostWorkerId

        fun enqueue(block: () -> Unit) {
            dispatchedCount.incrementAndGet()
            synchronized(lock) { tasks.addLast(block) }
        }

        fun drainOnce(): Boolean {
            var ran = false
            while (true) {
                val next = synchronized(lock) { if (tasks.isEmpty()) null else tasks.removeFirst() }
                    ?: break
                next()
                ran = true
            }
            return ran
        }

        val hostDispatcher =
            NativeHostMainDispatcher(
                isHostThread = ::isHostThread,
                dispatchToHost = ::enqueue,
            )

        val restore = NativeDesktopMainDispatcherInstaller.install(hostDispatcher)
        try {
            // Immediate executes synchronously on the host thread without enqueuing.
            val beforeImmediate = dispatchedCount.value
            val immediateRan = atomic(false)
            runBlocking {
                launch(Dispatchers.Main.immediate) {
                    assertTrue(isHostThread())
                    immediateRan.value = true
                }.join()
            }
            assertTrue(immediateRan.value)
            assertEquals(beforeImmediate, dispatchedCount.value)

            // Non-immediate Dispatchers.Main always posts to the host queue.
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val queuedDone = CompletableDeferred<Boolean>()
            scope.launch {
                val ranOnBackground =
                    withContext(Dispatchers.Default) {
                        !isHostThread()
                    }
                delay(20L)
                queuedDone.complete(ranOnBackground && isHostThread())
            }
            assertTrue(dispatchedCount.value > beforeImmediate)

            var spins = 0
            while (!queuedDone.isCompleted && spins < 500) {
                if (!drainOnce()) usleep(2_000u)
                spins++
            }
            assertTrue(queuedDone.isCompleted, "Expected Dispatchers.Main coroutine to complete")
            assertTrue(queuedDone.getCompleted())

            // Off-thread withContext(Dispatchers.Main.immediate) posts back to the host thread.
            val backgroundDone = CompletableDeferred<Boolean>()
            CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                assertFalse(isHostThread())
                val backOnHost = withContext(Dispatchers.Main.immediate) { isHostThread() }
                backgroundDone.complete(backOnHost)
            }
            spins = 0
            while (!backgroundDone.isCompleted && spins < 500) {
                if (!drainOnce()) usleep(2_000u)
                spins++
            }
            assertTrue(backgroundDone.isCompleted, "Expected background->Main.immediate to complete")
            assertTrue(backgroundDone.getCompleted())
        } finally {
            restore()
        }

        // After restore on Linux, Dispatchers.Main falls back to the original MissingMainDispatcher.
        assertFailsWith<NotImplementedError> {
            Dispatchers.Main.immediate
        }

        // Re-installing for a second application session works cleanly.
        val restoreAgain = NativeDesktopMainDispatcherInstaller.install(hostDispatcher)
        try {
            assertFalse(Dispatchers.Main.immediate.isDispatchNeeded(Dispatchers.Main.immediate))
        } finally {
            restoreAgain()
        }
    }
}
