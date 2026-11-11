package tiiehenry.android.app.snapshot.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 验收：AS-40.1。图标加载只经 `AppIconLoading.kt`，它在宿主 Activity 已销毁时不发起加载。 */
class AppIconLoadingSourceTest {

    @Test fun `no source starts a Glide load except the guarded helper`() {
        val root = packageDir()
        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "AppIconLoading.kt" }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    "${file.relativeTo(root)}:${index + 1}: ${line.trim()}".takeIf { "Glide.with(" in line }
                }
            }
            .toList()
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun `the helper checks the host before every Glide call`() {
        val text = File(packageDir(), "ui/AppIconLoading.kt").readText()
        val load = text.substringAfter("fun ImageView.loadAppIcon(").substringBefore("\n}\n")
        assertTrue(load.indexOf("if (hostDestroyed(context)) return") in 0 until load.indexOf("Glide.with(this)"))
        val clear = text.substringAfter("fun ImageView.clearAppIcon(").substringBefore("\n}\n")
        assertTrue("if (!hostDestroyed(context)) Glide.with(this).clear(this)" in clear)
    }

    private fun packageDir(): File {
        val relative = "src/main/java/tiiehenry/android/app/snapshot"
        var dir = File(System.getProperty("user.dir")).absoluteFile
        repeat(8) {
            File(dir, relative).takeIf { it.isDirectory }?.let { return it }
            File(dir, "app/$relative").takeIf { it.isDirectory }?.let { return it }
            dir = dir.parentFile ?: return@repeat
        }
        error("source directory not found: $relative")
    }
}
