package tiiehenry.android.app.snapshot.utils
// 验收：AS-67.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 读出时复制集合，模拟 MMKV 把整份集合写回。锁在调用方，和 AppSuspendTracker 一样。 */
class AppSuspendTrackerConcurrencyTest {

    @Test
    fun `sequential add and remove keeps only the entries still marked`() {
        val store = CopyOnReadStringSet()
        updatePendingSet(store::read, store::write) { it.add("a@0") }
        updatePendingSet(store::read, store::write) { it.add("b@1") }
        updatePendingSet(store::read, store::write) { it.remove("a@0") }
        updatePendingSet(store::read, store::write) { it.remove("missing@0") }
        assertEquals(setOf("b@1"), store.read())
    }

    @Test
    fun `locked updates keep every entry that is still marked`() {
        val store = CopyOnReadStringSet()
        val lock = Any()
        val threads = 4
        val rounds = 1000
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val expected = ConcurrentHashMap.newKeySet<String>()
        repeat(threads) { thread ->
            Thread {
                start.await()
                try {
                    repeat(rounds) { round ->
                        val key = "pkg$thread.$round@0"
                        synchronized(lock) {
                            updatePendingSet(store::read, store::write, { Thread.yield() }) { it.add(key) }
                        }
                        expected.add(key)
                        if (round % 3 == 0) {
                            synchronized(lock) {
                                updatePendingSet(store::read, store::write, { Thread.yield() }) {
                                    it.remove(key)
                                }
                            }
                            expected.remove(key)
                        }
                    }
                } finally {
                    done.countDown()
                }
            }.apply { isDaemon = true }.start()
        }
        start.countDown()
        assertTrue(done.await(30, TimeUnit.SECONDS))
        assertEquals(expected.toSet(), store.read())
    }

    @Test
    fun `without a lock two adds that both finish reading before either writes keep only one entry`() {
        val store = CopyOnReadStringSet()
        val bothRead = CountDownLatch(2)
        val go = CountDownLatch(1)
        fun add(key: String) {
            updatePendingSet(
                read = store::read,
                write = store::write,
                betweenReadAndWrite = {
                    Thread.yield()
                    bothRead.countDown()
                    check(bothRead.await(5, TimeUnit.SECONDS))
                    check(go.await(5, TimeUnit.SECONDS))
                },
            ) { it.add(key) }
        }
        val first = Thread { add("a@0") }.apply { isDaemon = true }
        val second = Thread { add("b@0") }.apply { isDaemon = true }
        first.start()
        second.start()
        assertTrue(bothRead.await(5, TimeUnit.SECONDS))
        go.countDown()
        first.join(5_000)
        second.join(5_000)
        assertFalse(first.isAlive)
        assertFalse(second.isAlive)
        val left = store.read()
        assertEquals(1, left.size)
        assertTrue(left.all { it == "a@0" || it == "b@0" })
    }

    @Test
    fun `tracker methods take the process lock around the shared set`() {
        val text = source("utils/AppSuspendTracker.kt")
        assertEquals(4, Regex("""synchronized\(lock\)""").findAll(text).count())
        assertTrue(text.contains("updatePendingSet(::readEntries, ::writeEntries)"))
        assertTrue(text.contains("pending_unsuspend_packages"))
    }

    private class CopyOnReadStringSet {
        @Volatile
        private var values: Set<String> = emptySet()

        fun read(): Set<String> = values

        fun write(next: Set<String>) {
            values = next.toSet()
        }
    }

    private fun source(relativeToPackage: String): String {
        val relative = "src/main/java/tiiehenry/android/app/snapshot/$relativeToPackage"
        var dir = File(System.getProperty("user.dir")).absoluteFile
        repeat(8) {
            val moduleFile = File(dir, relative)
            if (moduleFile.isFile) return moduleFile.readText()
            val repoFile = File(dir, "app/$relative")
            if (repoFile.isFile) return repoFile.readText()
            dir = dir.parentFile ?: return@repeat
        }
        error("$relativeToPackage not found from ${File(System.getProperty("user.dir")).absolutePath}")
    }
}
