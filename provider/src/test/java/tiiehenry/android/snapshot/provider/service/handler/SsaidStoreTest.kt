package tiiehenry.android.snapshot.provider.service.handler

import com.android.providers.settings.SettingsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 验收：AS-03.3。 */
class SsaidStoreTest {

    /** Stands in for `settings_ssaid.xml`: each state reads a copy and writes the whole map back. */
    private class Disk {
        @Volatile var entries: Map<String, String> = emptyMap()
        var failWrites = false
        val opens = AtomicInteger()
        val inside = AtomicInteger()
        val maxInside = AtomicInteger()

        fun open(@Suppress("UNUSED_PARAMETER") userId: Int, lock: Any): SettingsState {
            opens.incrementAndGet()
            return FakeState(this, lock, entries.toMutableMap())
        }
    }

    private class FakeState(
        private val disk: Disk,
        private val lock: Any,
        private val memory: MutableMap<String, String>,
    ) : SettingsState {
        private fun <T> guarded(block: () -> T): T {
            check(Thread.holdsLock(lock)) { "caller must hold the state lock" }
            disk.maxInside.accumulateAndGet(disk.inside.incrementAndGet(), ::maxOf)
            try {
                Thread.sleep(1)
                return block()
            } finally {
                disk.inside.decrementAndGet()
            }
        }

        override fun getSettingLocked(name: String): SettingsState.Setting = guarded {
            val value = memory[name]
            SettingsState.Setting { value }
        }

        override fun insertSettingLocked(
            name: String,
            value: String,
            tag: String?,
            makeDefault: Boolean,
            packageName: String,
        ): Boolean = guarded {
            if (memory[name] == value) false else {
                memory[name] = value
                true
            }
        }

        override fun persistSyncLocked(): Boolean = guarded {
            if (disk.failWrites) false else {
                disk.entries = memory.toMap()
                true
            }
        }
    }

    @Test fun `a write returns true only after the value is on disk`() {
        val disk = Disk()
        val store = SsaidStore(disk::open)

        assertTrue(store.write(0, "10123", "abc", "pkg"))
        assertEquals("abc", disk.entries["10123"])
        assertEquals("abc", store.read(0, "10123"))
    }

    @Test fun `a failed disk write returns false`() {
        val disk = Disk().apply { failWrites = true }
        val store = SsaidStore(disk::open)

        assertFalse(store.write(0, "10123", "abc", "pkg"))
        assertNull(disk.entries["10123"])
    }

    @Test fun `an unchanged value succeeds without a write`() {
        val disk = Disk().apply { entries = mapOf("10123" to "abc") }
        disk.failWrites = true
        val store = SsaidStore(disk::open)

        assertTrue(store.write(0, "10123", "abc", "pkg"))
    }

    @Test fun `each call re-reads the file so entries written by the system are kept`() {
        val disk = Disk()
        val store = SsaidStore(disk::open)

        assertTrue(store.write(0, "10001", "a", "one"))
        disk.entries = disk.entries + ("10002" to "fromSystem")
        assertTrue(store.write(0, "10003", "c", "three"))

        assertEquals(mapOf("10001" to "a", "10002" to "fromSystem", "10003" to "c"), disk.entries)
        assertEquals(2, disk.opens.get())
    }

    @Test fun `concurrent writes for different packages keep every entry`() {
        val disk = Disk()
        val stores = List(2) { SsaidStore(disk::open) }
        val count = 24
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val results = (0 until count).map { i ->
            pool.submit<Boolean> {
                start.await()
                stores[i % stores.size].write(0, "${10000 + i}", "v$i", "pkg$i")
            }
        }
        start.countDown()
        val ok = results.map { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()

        assertTrue(ok.all { it })
        assertEquals((0 until count).associate { "${10000 + it}" to "v$it" }, disk.entries)
        assertEquals(1, disk.maxInside.get())
    }
}
