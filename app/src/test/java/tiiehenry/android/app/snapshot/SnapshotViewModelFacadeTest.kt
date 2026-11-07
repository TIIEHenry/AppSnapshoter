package tiiehenry.android.app.snapshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

/**
 * 架构审查 r04-7：进程单例 [SnapshotViewModel] 不进任何 Activity 的 `ViewModelStore`。
 * 它不继承 androidx `ViewModel`（`viewModelScope` 因此无法编译），界面只经 `SnapshotApp.getViewModel()` 取得。
 * r04-5：`SnapGroup.apps` 与 `ArchivedApp.archives` 是不可变快照，读者不再对它们加锁。
 */
class SnapshotViewModelFacadeTest {

    @Test fun `SnapshotViewModel is not an androidx ViewModel`() {
        val text = File(appRoot(), "SnapshotViewModel.kt").readText()
        val declaration = Regex("""class\s+SnapshotViewModel\b[^{]*""").find(text)?.value
            ?: error("SnapshotViewModel declaration not found")
        assertFalse(declaration, "ViewModel()" in declaration)
        assertFalse("import androidx.lifecycle.ViewModel\n" in text)
    }

    @Test fun `no screen puts the singleton into a ViewModelStore`() {
        val offenders = sources().filter { (_, text) ->
            "SingletonViewModelFactory" in text ||
                Regex("""SnapshotViewModel\s+by\s+(activityViewModels|viewModels)""").containsMatchIn(text)
        }.map { it.first }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun `snapshot collections are read without locking them`() {
        val pattern = Regex("""synchronized\(\s*[\w.]*\b(apps|archives)\s*\)""")
        val offenders = sources().filter { (_, text) -> pattern.containsMatchIn(text) }.map { it.first }
        assertEquals(emptyList<String>(), offenders)
    }

    private fun sources(): List<Pair<String, String>> {
        val root = appRoot()
        return root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(root).invariantSeparatorsPath to it.readText() }
            .toList()
    }

    private fun appRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val root = File(dir, "app/src/main/java/tiiehenry/android/app/snapshot")
            if (root.isDirectory) return root
            dir = dir.parentFile
        }
        error("app sources not found")
    }
}
