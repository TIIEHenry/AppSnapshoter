package tiiehenry.android.snapshot.provider.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * A hung root process launch is rerun from the last task libsu handed out; both services share one
 * launcher, so near-simultaneous timeouts restart the process once.
 *
 * 验收：AS-37.4。
 */
class RootProcessLauncherTest {

    private var now = 0L
    private val runs = mutableListOf<Pair<String, Boolean>>()

    private val launcher = RootProcessLauncher<String>(
        execute = { task, restart -> runs += task to restart },
        restartIntervalMillis = 10_000,
        nanoTime = { now },
    )

    private fun advanceMillis(millis: Long) {
        now += TimeUnit.MILLISECONDS.toNanos(millis)
    }

    @Test fun `launch runs the task and restart reruns the latest one`() {
        launcher.launch("first")
        launcher.launch("second")
        assertTrue(launcher.restart())
        assertEquals(listOf("first" to false, "second" to false, "second" to true), runs)
    }

    @Test fun `restart without a launch task does nothing`() {
        assertFalse(launcher.restart())
        assertTrue(runs.isEmpty())
    }

    @Test fun `restarts within the interval are skipped, later ones run`() {
        launcher.launch("task")
        assertTrue(launcher.restart())
        advanceMillis(50)
        assertFalse("the other service timing out together", launcher.restart())
        advanceMillis(RootServiceBinding.BIND_TIMEOUT_MILLIS)
        assertTrue("the next timeout of one binding", launcher.restart())
        assertEquals(listOf("task" to false, "task" to true, "task" to true), runs)
    }
}
