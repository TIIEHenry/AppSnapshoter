package tiiehenry.android.snapshot.provider.filesystem

import android.os.IBinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.fs.CompressErrorCode

class ExtractPublishTest {
    @Test fun `scratch directories sit beside the target`() {
        val scratch = extractScratch("/data/user/0/pkg", "1")
        assertEquals("/data/user/0/.pkg.extract-1", scratch.temp)
        assertEquals("/data/user/0/.pkg.backup-1", scratch.backup)
        assertFalse(scratch.temp.startsWith("/data/user/0/pkg/"))
        assertFalse(scratch.backup.startsWith("/data/user/0/pkg/"))
    }

    @Test fun `a failed or cancelled extract leaves the preset file`() {
        val files = mutableMapOf("target/preset" to "old", "target/sibling" to "keep")
        files["temp/partial"] = "new"
        if (shouldCommitExtract(cancelled = true, extracted = false)) {
            publish(files)
        } else {
            discard(files, "temp")
        }
        assertEquals("old", files["target/preset"])
        assertEquals("keep", files["target/sibling"])
        assertFalse(files.keys.any { it.startsWith("temp") })
        assertFalse(shouldCommitExtract(cancelled = false, extracted = false))
    }

    @Test fun `a successful extract replaces the preset file`() {
        val files = mutableMapOf(
            "target/preset" to "old",
            "neighbor/keep" to "keep",
            "temp/from-archive" to "new"
        )
        assertTrue(shouldCommitExtract(cancelled = false, extracted = true))
        assertTrue(publish(files).replaced)
        assertEquals("new", files["target/from-archive"])
        assertEquals("keep", files["neighbor/keep"])
        assertFalse(files.containsKey("target/preset"))
        assertFalse(files.keys.any { it.startsWith("temp") || it.startsWith("backup") })
    }

    @Test fun `a failed publish restores the preset file`() {
        val files = mutableMapOf(
            "target/preset" to "old",
            "temp/from-archive" to "new"
        )
        assertFalse(publish(files, failTempMove = true).replaced)
        assertEquals("old", files["target/preset"])
        assertFalse(files.keys.any { it.startsWith("backup") || it.startsWith("temp") })
    }

    @Test fun `a replaced target stays replaced when backup deletion fails`() {
        val files = mutableMapOf(
            "target/preset" to "old",
            "temp/from-archive" to "new",
        )
        val result = publish(files, failBackupDelete = true)
        assertTrue(result.replaced)
        assertFalse(result.backupRemoved)
        assertEquals("new", files["target/from-archive"])
        assertEquals("old", files["backup/preset"])
    }

    @Test fun `a committed extract stays complete when cancellation arrived late`() {
        val finish = publishedExtract(committed = true, cancelled = true, measurement = Result.success(9L))
        assertTrue(finish.complete)
        assertEquals(9L, finish.targetSize)
    }

    @Test fun `a committed extract with a failed measurement stays complete at minus one`() {
        val finish = publishedExtract(
            committed = true,
            cancelled = false,
            measurement = Result.failure(IllegalStateException("Failed to calculate tree size for '/x', errno=13")),
        )
        assertTrue(finish.complete)
        assertEquals(-1L, finish.targetSize)
    }

    @Test fun `a cancel before commit is not complete`() {
        val finish = publishedExtract(committed = false, cancelled = true, measurement = Result.success(1L))
        assertFalse(finish.complete)
    }

    @Test fun `size failure after commit completes with minus one and no error`() {
        val callback = SizeCallback()
        val run = TaskRun(callback, "Decompression cancelled") { cancellation, events ->
            cancellation.cancel()
            reportPublishedExtract(
                committed = true,
                cancelled = cancellation.cancelled.get(),
                measurement = Result.failure(IllegalStateException("Failed to calculate tree size for '/x', errno=13")),
                sourceSize = 8L,
                events = events,
            )
        }
        assertEquals(CompressErrorCode.OK, run.start())
        assertEquals(1, callback.dones)
        assertEquals(-1L, callback.targetSize)
        assertEquals(0, callback.errors)
    }

    @Test fun `an uncommitted extract does not call onDone`() {
        var done = false
        reportPublishedExtract(
            committed = false,
            cancelled = true,
            measurement = Result.success(1L),
            sourceSize = 1L,
            events = object : TaskEvents {
                override fun started() = Unit
                override fun progress(bytesWritten: Long, bytesPerSecond: Long) = Unit
                override fun done(originSize: Long, targetSize: Long, md5: String) {
                    done = true
                }
            },
        )
        assertFalse(done)
    }

    private class SizeCallback : ICompressCallback {
        var targetSize: Long? = null
        var dones = 0
        var errors = 0
        override fun onStart() = Unit
        override fun onProgress(bytesWritten: Long, bytesPerS: Long) = Unit
        override fun onDone(originSize: Long, targetSize: Long, md5: String?) {
            dones += 1
            this.targetSize = targetSize
        }
        override fun onError(code: Int, msg: String?) {
            errors += 1
        }
        override fun asBinder(): IBinder? = null
    }

    private fun publish(
        files: MutableMap<String, String>,
        failTempMove: Boolean = false,
        failBackupDelete: Boolean = false,
    ): ExtractPublishResult =
        publishExtractedDirectory(
            "temp",
            "target",
            "backup",
            exists = { path -> files.keys.any { it == path || it.startsWith("$path/") } },
            move = { from, to ->
                val blocked = failTempMove && from == "temp"
                val keys = files.keys.filter { it == from || it.startsWith("$from/") }
                val occupied = files.keys.any { it == to || it.startsWith("$to/") }
                if (!blocked && keys.isNotEmpty() && !occupied) {
                    keys.forEach { key ->
                        files[to + key.removePrefix(from)] = files.remove(key)!!
                    }
                    true
                } else {
                    false
                }
            },
            delete = { path ->
                if (failBackupDelete && path == "backup") return@publishExtractedDirectory false
                val keys = files.keys.filter { it == path || it.startsWith("$path/") }
                keys.forEach { files.remove(it) }
                keys.isNotEmpty()
            }
        )

    private fun discard(files: MutableMap<String, String>, path: String) {
        files.keys.filter { it == path || it.startsWith("$path/") }.toList().forEach { files.remove(it) }
    }
}
