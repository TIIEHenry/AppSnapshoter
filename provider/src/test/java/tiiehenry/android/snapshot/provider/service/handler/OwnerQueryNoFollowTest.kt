package tiiehenry.android.snapshot.provider.service.handler

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `IFileSystem.getUid` / `getGid` report the path itself, like `getFileSecurityContext`:
 * a symlink planted at a restore target must not lend it the owner of whatever it points to.
 * `Os.lstat` needs a device, so this checks the source.
 */
class OwnerQueryNoFollowTest {

    @Test fun `owner queries use lstat`() {
        val text = moduleFile("src/main/java/tiiehenry/android/snapshot/provider/service/handler/FileSystemHandler.kt")
            .readText()
        for (name in listOf("getUid", "getGid")) {
            val start = text.indexOf("fun $name(path: String)")
            assertTrue("missing $name", start >= 0)
            val body = text.substring(start, text.indexOf("\n    }", start))
            assertTrue("$name must use Os.lstat:\n$body", "Os.lstat(path)" in body && "Os.stat(" !in body)
        }
    }

    private fun moduleFile(relative: String): File {
        val direct = File(relative)
        return if (direct.exists()) direct else File("provider", relative)
    }
}
