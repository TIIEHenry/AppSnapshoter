package tiiehenry.android.app.snapshot.main.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import java.io.File

/** 验收：AS-12.3。时间线导出带上快照引用的共享 APK，含 AS-02.4 的旧名 `{size}` 退路，重复导出覆盖。 */
class TimelineExportApksTest {

    @get:Rule val tmp = TemporaryFolder()

    private val key = TimelineEntryKey("g1", "com.example.app", 0)

    private fun pkg(versionCode: Long, size: Long, digest: String?) =
        MetaPackageInfo("App", "com.example.app", versionCode, "v", 0L, 0, 0L, size).apply { apkDigest = digest }

    private fun listDir(path: String): List<String>? = File(path).list()?.sorted()

    private fun fileCopy(source: String, target: String, overwrite: Boolean): Boolean =
        runCatching { File(source).copyRecursively(File(target), overwrite) }.getOrDefault(false)

    private fun write(dir: File, name: String, text: String) = File(dir, name).apply { parentFile!!.mkdirs(); writeText(text) }

    @Test fun `the export package directory holds snapshots and apks side by side`() {
        assertEquals("/out/g1/0/com.example.app", timelineExportPackageDir("/out", key))
        assertEquals("/out/g1/0/com.example.app/snap", timelineExportTargetPath("/out", key, "snap"))
    }

    @Test fun `each manifest's apk descriptor and payload are copied once, legacy name only as fallback`() {
        val packageDir = tmp.newFolder("group", "com.example.app")
        val v2 = File(packageDir, "apks/2")
        write(v2, "100-abc.json", "d2")
        write(v2, "100-abc.tar.zst", "p2")
        write(v2, "100.json", "legacy-same-version")
        write(v2, "100-def.json", "other digest")
        val v1 = File(packageDir, "apks/1")
        write(v1, "50.json", "d1")
        write(v1, "50.tar.zst", "p1")
        val v3 = File(packageDir, "apks/3")
        write(v3, "70.json", "d3")
        write(v3, "70.tar.zst", "p3")

        val exportDir = "/out/g1/0/com.example.app"
        val copies = timelineExportApkCopies(
            packageDir.path,
            exportDir,
            listOf(
                pkg(2, 100, "ABC"), pkg(2, 100, "abc"),
                pkg(1, 50, "zzz"),
                pkg(3, 70, null),
                pkg(4, 80, "missing"),
            ),
            ::listDir,
        )

        assertEquals(
            listOf(
                "${v2.path}/100-abc.json" to "$exportDir/apks/2/100-abc.json",
                "${v2.path}/100-abc.tar.zst" to "$exportDir/apks/2/100-abc.tar.zst",
                "${v1.path}/50.json" to "$exportDir/apks/1/50.json",
                "${v1.path}/50.tar.zst" to "$exportDir/apks/1/50.tar.zst",
                "${v3.path}/70.json" to "$exportDir/apks/3/70.json",
                "${v3.path}/70.tar.zst" to "$exportDir/apks/3/70.tar.zst",
            ),
            copies,
        )
    }

    @Test fun `an exported snapshot finds its apk where restore looks and a second export overwrites it`() {
        val packageDir = tmp.newFolder("group", "com.example.app")
        val v2 = File(packageDir, "apks/2")
        write(v2, "100-abc.json", "descriptor")
        val payload = write(v2, "100-abc.tar.zst", "payload")
        val snapshot = File(packageDir, "20261107_120000_000")
        write(snapshot, "meta-info.json", "{}")
        val info = pkg(2, 100, "abc")

        val exportPackageDir = timelineExportPackageDir(File(tmp.root, "out").path, key)
        fun export(): Boolean {
            val apkCopies = timelineExportApkCopies(packageDir.path, exportPackageDir, listOf(info), ::listDir)
            apkCopies.map { File(it.second).parentFile!! }.distinct().forEach { it.mkdirs() }
            val copies = apkCopies + (snapshot.path to timelineExportTargetPath(File(tmp.root, "out").path, key, snapshot.name))
            return copyExportArchives(copies, isCancelled = { false }, copyRecursively = ::fileCopy)
        }

        assertTrue(export())
        payload.writeText("payload v2")
        assertTrue(export())

        val apkDir = SharedApks.dir(exportPackageDir, info.versionCode)
        assertEquals("descriptor", File(apkDir, SharedApks.descriptorName(info)).readText())
        assertEquals("payload v2", File(apkDir, "100-abc.tar.zst").readText())
        assertTrue(File(exportPackageDir, "${snapshot.name}/meta-info.json").isFile)
    }
}
