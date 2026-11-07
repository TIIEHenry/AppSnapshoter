package tiiehenry.android.app.snapshot

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * New code in `:app` and `:provider` is Kotlin (AGENTS.md). The Java files that predate the rule
 * are listed here; the list only shrinks. A converted or deleted file must leave the list, and a
 * new `.java` file fails the build.
 */
class JavaSourceBaselineTest {

    @Test fun `no Java files beyond the baseline`() {
        assertEquals("write new code in Kotlin", emptyList<String>(), javaFiles() - BASELINE)
    }

    @Test fun `baseline lists only files that still exist`() {
        assertEquals("drop these from BASELINE", emptyList<String>(), (BASELINE - javaFiles().toSet()).sorted())
    }

    private fun javaFiles(): List<String> {
        val root = repoRoot()
        return MODULES.flatMap { module ->
            File(root, "$module/src/main").walkTopDown()
                .filter { it.isFile && it.extension == "java" }
                .map { it.relativeTo(root).invariantSeparatorsPath }
                .toList()
        }.sorted()
    }

    private companion object {
        val MODULES = listOf("app", "provider")

        /**
         * fastjson2 config and metadata beans whose public fields define `group.json`,
         * `groupset.json`, `items.json` and snapshot meta; the root binding client; vendored `nota`
         * utilities. Converting a bean needs read/write regression tests for its file format first.
         */
        val BASELINE = setOf(
            "app/src/main/java/tiiehenry/android/app/snapshot/archive/bean/MetaDataItem.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/archive/bean/MetaInfo.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/archive/bean/MetaPackageInfo.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/archive/bean/MetaPermission.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/archive/bean/TimeInfo.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/config/ActionConfig.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/config/ConfigFiles.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/config/ExcludeConfig.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/config/ExtraCompressItem.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/config/ExtraItemsConfig.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/config/GroupConfigData.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/config/GroupSetConfigData.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/config/ShotConfig.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/config/SortConfig.java",
            "app/src/main/java/tiiehenry/android/app/snapshot/config/VersionRetentionConfig.java",
            "provider/src/main/java/nota/io/StreamParallelCopier.java",
            "provider/src/main/java/nota/lang/reflect/ClassInfo.java",
            "provider/src/main/java/nota/lang/reflect/ReflectionCache.java",
            "provider/src/main/java/tiiehenry/android/snapshot/provider/service/SnapShotRootServiceClient.java",
        )

        fun repoRoot(): File {
            var dir: File? = File(System.getProperty("user.dir")).absoluteFile
            while (dir != null) {
                if (File(dir, "settings.gradle.kts").isFile && File(dir, "AGENTS.md").isFile) return dir
                dir = dir.parentFile
            }
            error("repo root not found from ${System.getProperty("user.dir")}")
        }
    }
}
