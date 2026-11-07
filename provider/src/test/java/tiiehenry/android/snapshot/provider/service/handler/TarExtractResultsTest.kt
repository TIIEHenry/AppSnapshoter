package tiiehenry.android.snapshot.provider.service.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.fs.TarExtractResult
import tiiehenry.android.snapshot.provider.filesystem.STDERR_IN_MESSAGE
import tiiehenry.android.snapshot.provider.filesystem.TaskRun
import tiiehenry.android.snapshot.provider.filesystem.TaskRunTest.RecordingCallback
import tiiehenry.android.snapshot.provider.filesystem.requireExtracted

/** 验收：AS-25.4。解压失败的分类错误码和 tar stderr 摘要经 `onError` 交回调用方。 */
class TarExtractResultsTest {

    @Test fun `a zero exit is OK`() {
        assertEquals(TarExtractResult.OK, tarExtractResult(0, "ignored"))
    }

    @Test fun `tar's own failure carries its exit code and the head of stderr`() {
        val result = tarExtractResult(2, "  tar: ./a: Cannot open: Permission denied\ntar: Exiting with failure status\n")
        assertEquals(CompressErrorCode.ERR_TAR_FAILED, result.code)
        assertEquals(
            "tar exited with code 2: tar: ./a: Cannot open: Permission denied\ntar: Exiting with failure status",
            result.message,
        )
    }

    @Test fun `stderr is cut to the same length as on the compress side`() {
        val result = tarExtractResult(2, "x".repeat(STDERR_IN_MESSAGE * 3))
        assertEquals("tar exited with code 2: " + "x".repeat(STDERR_IN_MESSAGE), result.message)
    }

    @Test fun `a tar that could not run or was killed is reported without stderr`() {
        val result = tarExtractResult(-1, "")
        assertEquals(CompressErrorCode.ERR_TAR_FAILED, result.code)
        assertEquals("tar could not run or was killed", result.message)
    }

    @Test fun `a refused target is ERR_ARGV_REJECTED with the reason`() {
        val result = extractRejected("extract target /data/system: OUTSIDE_DOMAIN")
        assertEquals(CompressErrorCode.ERR_ARGV_REJECTED, result.code)
        assertTrue(result.message, result.message.endsWith("extract target /data/system: OUTSIDE_DOMAIN"))
    }

    @Test fun `the task returns the root's code and passes its message to onError`() {
        listOf(
            tarExtractResult(2, "tar: Unexpected EOF in archive"),
            extractRejected("extract target /data/adb: OUTSIDE_DOMAIN"),
            TarExtractResult(CompressErrorCode.ERR_IO, "tar stream failed: EPIPE"),
        ).forEach { result ->
            val callback = RecordingCallback()
            val run = TaskRun(callback, "cancelled") { _, _ -> requireExtracted(result) }
            assertEquals(result.code, run.start())
            assertEquals(listOf("error:${result.code}:${result.message}"), callback.terminals)
        }
    }

    @Test fun `an OK result does not fail the task`() {
        val callback = RecordingCallback()
        val run = TaskRun(callback, "cancelled") { _, events ->
            requireExtracted(TarExtractResult.OK)
            events.done(1, 1, "")
        }
        assertEquals(CompressErrorCode.OK, run.start())
    }

    @Test fun `cancel still wins over the tar failure it causes`() {
        val callback = RecordingCallback()
        val run = TaskRun(callback, "cancelled") { cancellation, _ ->
            cancellation.cancel()
            requireExtracted(tarExtractResult(2, "tar: Unexpected EOF in archive"))
        }
        assertEquals(CompressErrorCode.ERR_CANCELLED, run.start())
        assertEquals(listOf("error:${CompressErrorCode.ERR_CANCELLED}:cancelled"), callback.terminals)
    }
}
