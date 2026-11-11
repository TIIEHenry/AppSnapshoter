package tiiehenry.android.app.snapshot.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 验收：AS-18.5。 */
class GroupLocalStorageTest {

    @Test fun `removed storage leaves the list and a failed removal is retried next start`() {
        val removed = mutableListOf<String>()
        val remaining = purgeDiscardedGroupStorage(setOf("a", "b"), registered = emptySet()) { id ->
            removed += id
            id == "a"
        }
        assertEquals(listOf("a", "b"), removed)
        assertEquals(setOf("b"), remaining)
    }

    @Test fun `a group registered again under the same id keeps its storage`() {
        val remaining = purgeDiscardedGroupStorage(setOf("a"), registered = setOf("a")) {
            error("must not remove a registered group's storage")
        }
        assertTrue(remaining.isEmpty())
    }

    @Test fun `every unregister path retires the group storage and none closes it in place`() {
        val repo = source("repository/AppDataRepository.kt")
        assertFalse(Regex("""\.mmkv\.clearAll\(\)""").containsMatchIn(repo))
        assertEquals(4, Regex("""GroupLocalStorage\.discard\(""").findAll(repo).count())
        val storage = source("config/GroupLocalStorage.kt")
        assertFalse(storage.substringAfter("fun discard(").substringBefore("\n    }").contains("removeStorage"))
        assertFalse(".close()" in storage)
    }

    @Test fun `files are purged at startup before any group object can exist`() {
        val app = source("SnapshotApp.kt")
        val init = app.indexOf("MMKV.initialize(this)")
        val purge = app.indexOf("GroupLocalStorage.purgeDiscarded()")
        val viewModel = app.indexOf("SnapshotViewModel()")
        assertTrue(init in 0 until purge)
        assertTrue(purge < viewModel)
    }

    private fun source(relative: String): String {
        val path = "src/main/java/tiiehenry/android/app/snapshot/$relative"
        var dir = File(System.getProperty("user.dir")).absoluteFile
        repeat(8) {
            File(dir, path).takeIf { it.isFile }?.let { return it.readText() }
            File(dir, "app/$path").takeIf { it.isFile }?.let { return it.readText() }
            dir = dir.parentFile ?: return@repeat
        }
        error("source not found: $relative")
    }
}
