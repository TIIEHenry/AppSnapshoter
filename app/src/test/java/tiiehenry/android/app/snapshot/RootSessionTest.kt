package tiiehenry.android.app.snapshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 架构审查 r02-7：root 判断不在主线程同步等待，结果不缓存，连接后的一次性任务（解冻遗留挂起）
 * 在之后的任意一次检查里补跑，跑成功一次后不再执行。验收：AS-31.1、AS-31.2。
 */
class RootSessionTest {

    private var root = false
    private var connected = true
    private var afterResult: () -> Boolean = { true }
    private var binds = 0
    private var afterRuns = 0
    private val errors = mutableListOf<String>()
    private val queued = ArrayDeque<Runnable>()

    private val session = RootSession(
        isRoot = { root },
        bindRootService = { binds++ },
        waitForConnection = { connected },
        afterConnection = { afterRuns++; afterResult() },
        background = { queued.addLast(it) },
        onError = { message, _ -> errors += message },
    )

    private fun drain() {
        while (queued.isNotEmpty()) queued.removeFirst().run()
    }

    @Test fun `no root means no bind and no post-connection work`() {
        assertFalse(session.check())
        drain()
        assertEquals(0, binds)
        assertEquals(0, afterRuns)
    }

    @Test fun `root granted after a denied check binds and recovers without restart`() {
        assertFalse(session.check())
        root = true
        assertTrue(session.check())
        drain()
        assertEquals(1, binds)
        assertEquals(1, afterRuns)
        assertTrue(session.afterConnectionDone)
    }

    @Test fun `binds once and runs the post-connection task once across checks`() {
        root = true
        session.check()
        drain()
        session.check()
        session.check()
        drain()
        assertEquals(1, binds)
        assertEquals(1, afterRuns)
    }

    @Test fun `overlapping checks schedule the post-connection task once`() {
        root = true
        session.check()
        session.check()
        assertEquals(1, queued.size)
        drain()
        assertEquals(1, afterRuns)
    }

    @Test fun `failed connection, busy guard and errors are retried on the next check`() {
        root = true
        connected = false
        session.check()
        drain()
        assertEquals(0, afterRuns)

        connected = true
        afterResult = { false }
        session.check()
        drain()
        assertEquals(1, afterRuns)
        assertFalse(session.afterConnectionDone)

        afterResult = { error("unsuspend failed") }
        session.check()
        drain()
        assertEquals(listOf("post-connection task failed"), errors)
        assertFalse(session.afterConnectionDone)

        afterResult = { true }
        session.check()
        drain()
        assertTrue(session.afterConnectionDone)
        assertEquals(3, afterRuns)
    }

    @Test fun `background check reports a failing root probe instead of throwing`() {
        val failing = RootSession(
            isRoot = { error("su timed out") },
            bindRootService = { binds++ },
            waitForConnection = { true },
            afterConnection = { true },
            background = { queued.addLast(it) },
            onError = { message, _ -> errors += message },
        )
        failing.checkInBackground()
        assertEquals(1, queued.size)
        drain()
        assertEquals(listOf("root check failed"), errors)
        assertEquals(0, binds)
    }

    @Test fun `startup keeps the shell order and probes root only through the session`() {
        val app = source("SnapshotApp.kt")
        val onCreate = app.substring(app.indexOf("override fun onCreate()"))
        val order = listOf(
            "MMKV.initialize",
            "AppShell.initMainShell",
            "ProvidersImpl(this)",
            "RootSession(",
            "Shell.getShell().isRoot",
            "rootSession.checkInBackground()",
        ).map { it to onCreate.indexOf(it) }
        order.forEach { (token, index) -> assertTrue("$token missing from onCreate", index >= 0) }
        assertEquals(order.sortedBy { it.second }, order)
        assertEquals(1, Regex("""Shell\.getShell\(\)""").findAll(app).count())
        assertFalse("MainActivity must ask RootSession", "Shell.getShell()" in source("main/MainActivity.kt"))
    }

    private fun source(path: String): String {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val file = File(dir, "app/src/main/java/tiiehenry/android/app/snapshot/$path")
            if (file.isFile) return file.readText()
            dir = dir.parentFile
        }
        error("$path not found")
    }
}
