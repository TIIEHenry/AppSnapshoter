package tiiehenry.android.app.snapshot.archive.make

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * 验收 I1 的「取消只有一个来源」：`app` 主源码里名字含 cancel 的原子标志只允许出现在
 * [TaskSession]（会话取消）和 [LocalTaskRun]（单个任务自身的契约）里。批处理、存档、恢复的取消意图
 * 一律经 [TaskSession]，不在调用方另设一对 `AtomicBoolean`。
 */
class CancelFlagSourceGuardTest {
    private val allowed = setOf("TaskSession.kt", "LocalTask.kt")
    private val flag = Regex("""(?i)\b\w*cancel\w*\s*(?::\s*Atomic(?:Boolean|Reference)\b|=\s*Atomic(?:Boolean|Reference)\s*[<(])""")

    @Test fun `no cancel flag outside TaskSession`() {
        val offenders = sourceRoot().walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name !in allowed }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if (flag.containsMatchIn(line)) "${file.name}:${index + 1}: ${line.trim()}" else null
                }
            }
            .toList()
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun `the pattern catches the shapes it guards against`() {
        listOf(
            "val isForceCancelled = AtomicBoolean(false)",
            "isCanceled: AtomicBoolean,",
            "private val cancelRequested = AtomicReference<Boolean>(false)",
        ).forEach { assert(flag.containsMatchIn(it)) { it } }
        assert(!flag.containsMatchIn("val failed = AtomicBoolean(false)"))
    }

    private fun sourceRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            listOf("src/main/java", "app/src/main/java").map { File(dir, it) }.firstOrNull { it.isDirectory }
                ?.let { return it }
            dir = dir.parentFile
        }
        error("app/src/main/java not found")
    }
}
