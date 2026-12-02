package io.github.erikfrish.herdline.service

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class ForwardEachTest {
    @Test fun aNewMapReplacesTheLastMapsCollectorsInsteadOfAddingToThem() = runBlocking {
        val maps = MutableStateFlow(mapOf("a" to "a"))
        val active = AtomicInteger()
        val scope = CoroutineScope(Dispatchers.Default)
        scope.launch {
            forwardEach(maps) {
                active.incrementAndGet()
                try { awaitCancellation() } finally { active.decrementAndGet() }
            }
        }
        suspend fun settle(expected: Int) = withTimeout(5_000) { while (active.get() != expected) delay(5) }
        settle(1)
        maps.value = mapOf("a" to "a", "b" to "b")
        settle(2)
        maps.value = mapOf("a" to "a", "b" to "b", "c" to "c")
        settle(3)
        delay(100)
        assertEquals(3, active.get())
        maps.value = mapOf("c" to "c")
        settle(1)
        scope.cancel()
    }
}
