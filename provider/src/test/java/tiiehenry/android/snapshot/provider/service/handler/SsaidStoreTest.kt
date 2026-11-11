package tiiehenry.android.snapshot.provider.service.handler

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 验收：AS-03.3。 */
class SsaidStoreTest {

    /** Stands in for `settings_ssaid.xml`; checks that no two calls touch it at once. */
    private class Disk : SsaidFile {
        @Volatile var bytes: ByteArray? = null
        var failWrites = false
        val reads = AtomicInteger()
        val writes = AtomicInteger()
        private val inside = AtomicInteger()
        val maxInside = AtomicInteger()

        private fun <T> guarded(block: () -> T): T {
            maxInside.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
            try {
                Thread.sleep(1)
                return block()
            } finally {
                inside.decrementAndGet()
            }
        }

        override fun read(): ByteArray? = guarded {
            reads.incrementAndGet()
            bytes
        }

        override fun replace(bytes: ByteArray) = guarded {
            if (failWrites) throw IOException("write failed")
            writes.incrementAndGet()
            this.bytes = bytes
        }

        override val binaryWhenNew = false

        fun value(name: String) = bytes?.let { SsaidXml.read(it, name) }
    }

    @Test fun `a write returns only after the value is on disk`() {
        val disk = Disk()
        val store = SsaidStore { disk }

        store.write(0, "10123", "abc", "pkg")
        assertEquals("abc", disk.value("10123"))
        assertEquals("abc", store.read(0, "10123"))
    }

    @Test fun `a failed disk write throws and leaves the file as it was`() {
        val disk = Disk()
        val store = SsaidStore { disk }
        store.write(0, "10123", "abc", "pkg")
        val before = disk.bytes
        disk.failWrites = true

        try {
            store.write(0, "10123", "def", "pkg")
            fail("expected the write failure")
        } catch (_: IOException) {
        }
        assertArrayEquals(before, disk.bytes)
    }

    @Test fun `an unchanged value succeeds without a write`() {
        val disk = Disk()
        val store = SsaidStore { disk }
        store.write(0, "10123", "abc", "pkg")
        disk.failWrites = true

        store.write(0, "10123", "abc", "pkg")
        assertEquals(1, disk.writes.get())
    }

    @Test fun `each call re-reads the file so entries written by the system are kept`() {
        val disk = Disk()
        val store = SsaidStore { disk }

        store.write(0, "10001", "a", "one")
        disk.bytes = SsaidXml.put(disk.bytes, "10002", "fromSystem", "two", false)
        store.write(0, "10003", "c", "three")

        assertEquals("a", disk.value("10001"))
        assertEquals("fromSystem", disk.value("10002"))
        assertEquals("c", disk.value("10003"))
        assertEquals(2, disk.reads.get())
    }

    @Test fun `concurrent writes for different packages keep every entry`() {
        val disk = Disk()
        val stores = List(2) { SsaidStore { disk } }
        val count = 24
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val results = (0 until count).map { i ->
            pool.submit<Unit> {
                start.await()
                stores[i % stores.size].write(0, "${10000 + i}", "v$i", "pkg$i")
            }
        }
        start.countDown()
        results.forEach { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()

        (0 until count).forEach { assertEquals("v$it", disk.value("${10000 + it}")) }
        assertEquals(1, disk.maxInside.get())
        assertTrue(disk.writes.get() == count)
    }
}
