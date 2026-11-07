package tiiehenry.android.snapshot.provider.service.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import tiiehenry.android.snapshot.provider.filesystem.buildMultiTarCommand
import tiiehenry.android.snapshot.provider.filesystem.buildSingleTarCommand
import java.io.File
import java.nio.file.Files

/** 验收：AS-13.1。 */
class TarArgvValidatorTest {

    private fun accept(argv: List<String>) = TarArgvValidator.require(argv.toTypedArray())

    private fun reject(argv: List<String>) {
        assertThrows(argv.toString(), IllegalArgumentException::class.java) {
            TarArgvValidator.require(argv.toTypedArray())
        }
    }

    private val create = listOf("tar", "-cpf", "-", "-C", "/data/user/0/com.example")
    private val extract = extractTarArgv("/data/user/0/.com.example.extract-1").toList()

    // ---------- every argv the app builds ----------

    @Test fun `createTarArchive argv for a directory is accepted`() {
        accept(buildSingleTarCommand("-", "/data/user/0/com.example", ".", emptyList(), emptyList()))
    }

    @Test fun `createTarArchive argv for a single file with a dashed name is accepted`() {
        accept(buildSingleTarCommand("-", "/data/media/0/Download", "-secret.txt", emptyList(), emptyList()))
    }

    @Test fun `createTarArchive keeps untrusted exclude patterns as values`() {
        val patterns = listOf("cache", "code_cache/*", "", "--to-command=sh", "-I sh", "\$(id)", "a\nb")
        accept(buildSingleTarCommand("-", "/data/user/0/com.example", ".", patterns, listOf("/data/local/tmp/x.lst")))
    }

    @Test fun `createTarArchiveForMultiple argv is accepted`() {
        accept(buildMultiTarCommand("-", listOf("/data/user/0/pkg", "/data/user_de/0/pkg", "/sdcard/-dash")))
        accept(buildMultiTarCommand("-", listOf("/data/user/0/alpha", "/sdcard/beta")))
    }

    @Test fun `extract argv is accepted`() {
        accept(extract)
    }

    @Test fun `short mode clusters are expanded letter by letter`() {
        listOf("-cf", "-pcf").forEach { accept(listOf("tar", it, "-")) }
        listOf("-xf", "-pxf").forEach { accept(listOf("tar", it, "-", "-C", "/data/user/0/.pkg.extract-1")) }
    }

    @Test fun `extraction needs a target directory inside the extraction domain`() {
        reject(listOf("tar", "-xpf", "-"))
        listOf(
            "/data/system/users/0",
            "/data/adb/modules",
            "/data/local/tmp/as06",
            "/data/user/0",
            "/storage/emulated/0",
            "/storage/emulated/0/Android/data",
            "/sdcard/../data/system",
        ).forEach { reject(listOf("tar", "-xpf", "-", "-C", it)) }
        reject(listOf("tar", "-xpf", "-", "-C", "/data/user/0/.pkg.extract-1", "-C", "/data/system"))
        assertThrows(IllegalArgumentException::class.java) { extractTarArgv("/data/system") }
    }

    @Test fun `extract target is reported only for the extraction shape`() {
        assertEquals("/data/user/0/.com.example.extract-1", TarArgvValidator.extractTarget(extract.toTypedArray()))
        assertEquals(null, TarArgvValidator.extractTarget(create.toTypedArray()))
    }

    @Test fun `anything after the end-of-options marker is a member name`() {
        accept(create + listOf("--", "-I", "--to-command=sh", "--checkpoint-action=exec=sh", "."))
    }

    // ---------- options that run programs ----------

    @Test fun `options that execute programs are rejected in every mode`() {
        val hostile = listOf(
            listOf("-I", "sh"),
            listOf("--use-compress-program=sh"),
            listOf("--use-compress-program", "sh"),
            listOf("--to-command=sh"),
            listOf("--checkpoint=1", "--checkpoint-action=exec=sh"),
            listOf("--checkpoint-action=exec=sh"),
            listOf("--rsh-command=/system/bin/sh"),
            listOf("-F", "sh"),
            listOf("--info-script=sh"),
            listOf("--new-volume-script=sh"),
            listOf("-z"),
            listOf("--zstd"),
            listOf("--force-local"),
            listOf("--to-com=sh"),
            listOf("--use=sh"),
        )
        hostile.forEach { extra ->
            reject(create + extra)
            reject(extract + extra)
        }
    }

    @Test fun `options that read further arguments from a file are rejected`() {
        listOf(
            listOf("-T", "/data/local/tmp/list"),
            listOf("--files-from=/data/local/tmp/list"),
            listOf("--exclude-from=/data/local/tmp/list"),
            listOf("--exclude", "cache"),
        ).forEach { reject(create + it) }
    }

    // ---------- mode and archive ----------

    @Test fun `mode clusters outside c x p f are rejected`() {
        listOf("-cpfI", "-cIf", "-cpxf", "-cpff", "-cp", "-pf", "-f", "--cpf", "cpf", "-", "-cpf=-", "-tf")
            .forEach { reject(listOf("tar", it, "-")) }
    }

    @Test fun `the archive must be stdin or stdout`() {
        listOf("host:/data/x.tar", "/data/local/tmp/out.tar", "-I", "", "--").forEach { archive ->
            reject(listOf("tar", "-cpf", archive))
            reject(listOf("tar", "-xpf", archive, "-C", "/data/x"))
        }
    }

    @Test fun `argv must start with tar and a mode`() {
        reject(emptyList())
        reject(listOf("tar"))
        reject(listOf("tar", "-cpf"))
        reject(listOf("sh", "-cpf", "-"))
        reject(listOf("/system/bin/tar", "-cpf", "-"))
    }

    // ---------- operands ----------

    @Test fun `directory options need an absolute path`() {
        listOf("relative", ".", "-I", "", "--to-command=sh").forEach { value ->
            reject(listOf("tar", "-cpf", "-", "-C", value))
            reject(listOf("tar", "-xpf", "-", "-C", value))
            reject(listOf("tar", "-cpf", "-", "-X", value))
        }
        reject(listOf("tar", "-cpf", "-", "-C"))
        reject(listOf("tar", "-cpf", "-", "-X"))
    }

    @Test fun `bare operands before the end-of-options marker are rejected`() {
        listOf("member", "-secret", "/data/x").forEach { reject(create + it) }
    }

    @Test fun `empty member names are rejected`() {
        reject(create + "--add-file=")
        reject(create + listOf("--", ""))
    }

    @Test fun `extraction takes only a target directory`() {
        listOf(
            listOf("--", "member"),
            listOf("--exclude=x"),
            listOf("-X", "/data/x"),
            listOf("--add-file=x"),
            listOf("member"),
        ).forEach { reject(extract + it) }
    }

    // ---------- real GNU tar ----------

    @Test fun `gnu tar treats accepted hostile values as patterns and names`() {
        val root = Files.createTempDirectory("tar-argv").toFile()
        try {
            val marker = File(root, "marker")
            val source = File(root, "src").apply { mkdirs() }
            File(source, "keep.txt").writeText("keep")
            File(source, "--to-command=sh").writeText("name")
            val archive = File(root, "out.tar")
            val createArgv = buildSingleTarCommand(
                "-", source.path, ".",
                listOf("--to-command=touch ${marker.path}", "--checkpoint-action=exec=touch ${marker.path}"),
                emptyList()
            )
            TarArgvValidator.require(createArgv.toTypedArray())
            assertEquals(0, run(createArgv, stdout = archive))

            val out = File(root, "out").apply { mkdirs() }
            assertEquals(0, run(listOf("tar", "-xpf", "-", "-C", out.path), stdin = archive))
            assertEquals("keep", File(out, "keep.txt").readText())
            assertEquals("name", File(out, "--to-command=sh").readText())
            assertFalse(marker.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun run(command: List<String>, stdout: File? = null, stdin: File? = null): Int {
        val builder = ProcessBuilder(command)
        stdout?.let { builder.redirectOutput(it) }
        stdin?.let { builder.redirectInput(it) }
        val process = builder.redirectError(ProcessBuilder.Redirect.INHERIT).start()
        return process.waitFor()
    }
}
