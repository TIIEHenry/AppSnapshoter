package tiiehenry.android.snapshot.provider.service.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.snapshot.provider.filesystem.buildMultiTarCommand
import tiiehenry.android.snapshot.provider.filesystem.buildSingleTarCommand
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** 验收：AS-06.7。Root 打包入口按允许域校验 tar 要读的每个成员，含解析符号链接之后的路径。 */
class RootArchiveSourcesTest {
    private val links = mapOf(
        "/storage/emulated/0/Download/link" to "/data/system",
        "/data/user/0/com.example/files/up" to "/data/adb",
        "/storage/emulated/0/Download/apk" to "/data/app/~~a==/com.example-b==",
    )
    private val sources = RootArchiveSources { path ->
        links.entries.fold(path) { current, (link, target) ->
            if (current == link || current.startsWith("$link/")) target + current.removePrefix(link) else current
        }
    }

    private fun members(argv: List<String>): List<TarCreateMember> {
        val array = argv.toTypedArray()
        TarArgvValidator.require(array)
        return TarArgvValidator.createMembers(array)
    }

    private fun accepted(argv: List<String>, sources: RootArchiveSources = this.sources) =
        members(argv).forEach(sources::require)

    private fun rejected(argv: List<String>, sources: RootArchiveSources = this.sources) {
        assertThrows(argv.toString(), IllegalArgumentException::class.java) {
            members(argv).forEach(sources::require)
        }
    }

    private fun single(directory: String, member: String = ".") =
        buildSingleTarCommand("-", directory, member, listOf("cache"), emptyList())

    // ---------- every source ArchiveMaker builds ----------

    @Test fun `data item directories of every kind and user pass`() {
        listOf(
            "/data/user/0/com.example",
            "/data/user_de/0/com.example",
            "/data/user/10/com.example",
            "/data/media/0/Android/data/com.example",
            "/data/media/0/Android/obb/com.example",
            "/data/media/0/Android/media/com.example",
            "/data/media/10/Android/data/com.example",
        ).forEach { accepted(single(it)) }
    }

    @Test fun `extra items inside the domain pass as directories and files`() {
        accepted(single("/storage/emulated/0/Download/notes"))
        accepted(single("/sdcard/Documents"))
        accepted(single("/data/user/0/com.example/files"))
        accepted(single("/storage/emulated/0/Download", "-secret.txt"))
        accepted(single("/storage/emulated/0", "top-level.txt"))
        accepted(single("/data/user/0/com.example/shared_prefs", "prefs.xml"))
    }

    @Test fun `installed APK sets pass, including splits, system apps and adopted storage`() {
        val dir = "/data/app/~~a1B2==/com.example-c3D4=="
        accepted(buildMultiTarCommand("-", listOf("$dir/base.apk", "$dir/split_config.arm64_v8a.apk")))
        accepted(buildMultiTarCommand("-", listOf("/system/app/Foo/Foo.apk")))
        accepted(buildMultiTarCommand("-", listOf("/product/priv-app/Bar/Bar.apk", "/system_ext/app/Baz/Baz.apk")))
        accepted(buildMultiTarCommand("-", listOf("/mnt/expand/1234-abcd/app/~~x==/com.example-y==/base.apk")))
        accepted(buildMultiTarCommand("-", listOf("/data/app/a/base.apk", "/data/app/b/base.apk")))
    }

    @Test fun `the extract shape has no create members`() {
        assertEquals(emptyList<TarCreateMember>(), members(extractTarArgv("/data/user/0/.com.example.extract-1").toList()))
    }

    // ---------- outside the domain ----------

    @Test fun `sources outside the domain are rejected`() {
        listOf("/data/system", "/data/adb", "/data/misc/wifi", "/data/local/tmp", "/data/user/0",
            "/storage/emulated/0", "/storage/emulated/0/Android/data", "/data/app/~~a==/com.example-b==",
            "/system/etc", "/").forEach { rejected(single(it)) }
        rejected(single("/data/system", "packages.xml"))
        rejected(single("/data/misc/keystore", "user_0"))
    }

    @Test fun `only apk files count under install roots`() {
        listOf("/data/app/~~a==/com.example-b==/oat/arm64/base.odex", "/system/etc/hosts",
            "/system/build.prop", "/data/app/x.apk/../../system/packages.xml", "/apex/com.android.art/x.apk",
            "/mnt/expand/1234/app/base.apk".replace("/app/", "/user/"),
        ).forEach { rejected(buildMultiTarCommand("-", listOf(it))) }
    }

    @Test fun `member names cannot leave the -C directory`() {
        rejected(single("/data/user/0/com.example", "../../system/packages.xml"))
        rejected(single("/data/user/0/com.example", "files/../../../system"))
        rejected(single("/data/user/0/com.example", "./files"))
        rejected(single("/data/user/0/com.example", "files/"))
        rejected(listOf("tar", "-cpf", "-", "-C", "/data/user/0/com.example", "--add-file=../../system"))
    }

    @Test fun `an absolute member is checked as itself whatever the -C`() {
        rejected(listOf("tar", "-cpf", "-", "-C", "/data/user/0/com.example", "--", "/data/system/packages.xml"))
        accepted(listOf("tar", "-cpf", "-", "-C", "/data/system", "--", "/data/user/0/com.example"))
    }

    @Test fun `a relative member needs a -C before it`() {
        rejected(listOf("tar", "-cpf", "-", "--add-file=base.apk", "-C", "/data/app/a"))
        rejected(listOf("tar", "-cpf", "-", "--", "."))
    }

    @Test fun `each member is taken against the last -C before it`() {
        assertEquals(
            listOf(
                TarCreateMember("/data/user/0/a/x", followsLast = false),
                TarCreateMember("/data/user/0/b/y/z", followsLast = false),
            ),
            members(listOf("tar", "-cpf", "-", "-C", "/data/user/0/a", "--add-file=x",
                "-C", "/data/user/0/b/", "--add-file=y/z")),
        )
        rejected(listOf("tar", "-cpf", "-", "-C", "/data/user/0/a", "--add-file=x", "-C", "/data/system", "--add-file=y"))
    }

    // ---------- symlinks ----------

    @Test fun `a -C directory that resolves out of the domain is rejected`() {
        rejected(single("/storage/emulated/0/Download/link"))
        rejected(single("/data/user/0/com.example/files/up"))
    }

    @Test fun `a member below a symlinked directory is checked where it resolves`() {
        rejected(single("/storage/emulated/0/Download", "link/packages.xml"))
        rejected(single("/storage/emulated/0/Download/link", "packages.xml"))
        accepted(buildMultiTarCommand("-", listOf("/storage/emulated/0/Download/apk/base.apk")))
    }

    @Test fun `a named member that is itself a symlink passes because tar stores the link`() {
        accepted(single("/storage/emulated/0/Download", "link"))
    }

    @Test fun `domain checks run before resolving and an unresolvable member is rejected`() {
        var resolved = false
        rejected(single("/data/system"), RootArchiveSources { resolved = true; it })
        assertFalse(resolved)
        rejected(single("/storage/emulated/0/Download/x"), RootArchiveSources { throw IOException("loop") })
    }

    // ---------- real GNU tar ----------

    @Test fun `gnu tar archives a named symlink member as the link and enters a -C symlink`() {
        val root = Files.createTempDirectory("tar-src").toFile()
        try {
            val outside = File(root, "outside").apply { mkdirs() }
            File(outside, "secret").writeText("SECRET-CONTENT")
            val source = File(root, "source").apply { mkdirs() }
            Files.createSymbolicLink(File(source, "link").toPath(), outside.toPath())

            val named = run(listOf("tar", "-cpf", "-", "-C", source.path, "--", "link"))
            assertFalse(String(named, Charsets.ISO_8859_1).contains("SECRET-CONTENT"))

            val entered = run(listOf("tar", "-cpf", "-", "-C", File(source, "link").path, "--", "."))
            assertTrue(String(entered, Charsets.ISO_8859_1).contains("SECRET-CONTENT"))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun run(command: List<String>): ByteArray {
        val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val bytes = process.inputStream.readBytes()
        assertEquals(0, process.waitFor())
        return bytes
    }
}
