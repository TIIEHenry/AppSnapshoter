package tiiehenry.android.snapshot.provider.service

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Binder parcels only a fixed set of exceptions (SecurityException,
 * IllegalArgumentException, IllegalStateException, ...). A RemoteException
 * thrown by a root-side method is not carried: the caller reads an empty reply
 * as 0, false, null or an empty list.
 *
 * 验收：AS-13.4。
 */
class RootServiceExceptionsTest {

    private val rootSideDirs = listOf(
        "src/main/java/tiiehenry/android/snapshot/provider/service",
        "src/main/java/tiiehenry/android/snapshot/provider/root",
        "src/main/java/tiiehenry/android/snapshot/provider/filesystem/root",
    )

    // The binding client runs in the app process.
    private val appSide = setOf("RootServiceBinding.kt", "RootServiceBindings.kt")

    private val construction = Regex("""\bRemoteException\s*\(""")

    @Test fun `root-side code does not construct RemoteException`() {
        val sources = rootSideDirs.flatMap { relative ->
            val dir = moduleFile(relative)
            assertTrue("missing $relative", dir.isDirectory)
            dir.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") && it.name !in appSide }.toList()
        }
        assertTrue(sources.any { it.name == "SnapshotRootService.kt" })
        assertTrue(sources.any { it.name == "PermissionManagementHandler.kt" })
        val offenders = sources.flatMap { file ->
            file.readLines().mapIndexedNotNull { index, line ->
                "${file.name}:${index + 1}: ${line.trim()}".takeIf { construction.containsMatchIn(line) }
            }
        }
        assertTrue(offenders.joinToString("\n"), offenders.isEmpty())
    }

    private fun moduleFile(relative: String): File {
        val direct = File(relative)
        return if (direct.exists()) direct else File("provider", relative)
    }
}
