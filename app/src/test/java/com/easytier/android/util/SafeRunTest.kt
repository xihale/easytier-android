package com.easytier.android.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SafeRunTest {
    @Test
    fun executesNormalBlock() {
        var executed = false
        runIgnoringExceptions {
            executed = true
        }
        assertTrue(executed)
    }

    @Test
    fun ignoresNonCancellationExceptions() {
        var reachedAfter = false
        runIgnoringExceptions {
            throw IllegalStateException("boom")
        }
        runIgnoringExceptions {
            throw IOException("io failure")
        }
        reachedAfter = true
        assertTrue(reachedAfter)
    }

    @Test
    fun rethrowsCancellationExceptionInRegularCall() {
        var caught: CancellationException? = null
        try {
            runIgnoringExceptions {
                throw CancellationException("cancelled")
            }
        } catch (e: CancellationException) {
            caught = e
        }
        assertEquals("cancelled", caught?.message)
    }

    @Test
    fun rethrowsCancellationExceptionInSuspendingCall() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            var continuedAfterBlock = false

            val job =
                launch {
                    runIgnoringExceptions {
                        started.complete(Unit)
                        delay(Long.MAX_VALUE)
                    }
                    continuedAfterBlock = true
                }

            started.await()
            job.cancelAndJoin()

            assertTrue(job.isCancelled)
            assertFalse(continuedAfterBlock)
        }

    @Test
    fun doesNotSwallowErrors() {
        var caught: AssertionError? = null
        try {
            runIgnoringExceptions {
                throw AssertionError("fatal")
            }
        } catch (e: AssertionError) {
            caught = e
        }
        assertEquals("fatal", caught?.message)
    }
}
