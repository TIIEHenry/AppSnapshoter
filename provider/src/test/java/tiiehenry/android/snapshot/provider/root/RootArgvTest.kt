package tiiehenry.android.snapshot.provider.root
// 验收：AS-49.1、AS-50.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RootArgvTest {

    private val hostile = listOf(
        "\$(touch x)",
        "`touch x`",
        "a\"b",
        "a'b",
        "a\nb",
        "a; touch x",
    )

    // ---------- ShellArgs.quote ----------

    @Test fun `quote wraps plain text in single quotes`() {
        assertEquals("'/data/app/base.apk'", ShellArgs.quote("/data/app/base.apk"))
    }

    @Test fun `quote leaves command substitution literal`() {
        assertEquals("'\$(touch x)'", ShellArgs.quote("\$(touch x)"))
        assertEquals("'`touch x`'", ShellArgs.quote("`touch x`"))
        assertEquals("'a; touch x'", ShellArgs.quote("a; touch x"))
        assertEquals("'a\"b'", ShellArgs.quote("a\"b"))
    }

    @Test fun `quote closes and reopens around a single quote`() {
        assertEquals("'a'\\''b'", ShellArgs.quote("a'b"))
    }

    @Test fun `quote rejects line breaks and NUL`() {
        listOf("a\nb", "a\rb", "a\u0000b").forEach { arg ->
            assertThrows(IllegalArgumentException::class.java) { ShellArgs.quote(arg) }
        }
    }

    @Test fun `quoted arguments reach sh as one literal word each`() {
        val dir = Files.createTempDirectory("shellargs").toFile()
        try {
            val marker = File(dir, "x")
            val inputs = listOf(
                "\$(touch ${marker.path})",
                "`touch ${marker.path}`",
                "a\"b",
                "a'b",
                "a; touch ${marker.path}",
            )
            val script = "printf '%s\\n' " + ShellArgs.join(inputs)
            val process = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(0, process.waitFor())
            assertEquals(inputs, output.trimEnd('\n').split('\n'))
            assertFalse(marker.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- PackageNames ----------

    @Test fun `ordinary package names are valid`() {
        listOf("android", "com.example.app", "com.Example_1.app2", "a.b_c.D9").forEach {
            assertTrue(it, PackageNames.isValid(it))
            assertEquals(it, PackageNames.require(it))
        }
    }

    @Test fun `package names with shell metacharacters are rejected`() {
        (hostile + listOf("com.example.app;id", "com.example app", "com..app", ".com.app", "com.app.",
            "1com.app", "com.1app", "com-app", "", "com.app\u0000")).forEach { name ->
            assertFalse(name, PackageNames.isValid(name))
            assertThrows(IllegalArgumentException::class.java) { PackageNames.require(name) }
        }
        assertFalse(PackageNames.isValid(null))
    }

    // ---------- SecurityContexts ----------

    @Test fun `app data contexts are valid`() {
        listOf(
            "u:object_r:app_data_file:s0:c512,c768",
            "u:object_r:media_rw_data_file:s0",
            "u:object_r:system_data_file:s0-s0:c0.c1023",
            "u:object_r:app_data_file",
        ).forEach { assertTrue(it, SecurityContexts.isValid(it)) }
    }

    @Test fun `contexts that could be options or shell text are rejected`() {
        (hostile + listOf("-R", "-hR u:object_r:x:s0", "u:object_r:x:s0 /system", "u:object_r", ""))
            .forEach { assertFalse(it, SecurityContexts.isValid(it)) }
    }

    // ---------- argv construction ----------

    @Test fun `package commands keep the package name as the last single argument`() {
        val pkg = "com.example.app"
        assertEquals(listOf("/system/bin/cmd", "activity", "force-stop", "--user", "10", pkg), RootArgv.amForceStop(10, pkg))
        assertEquals(listOf("/system/bin/cmd", "package", "clear", "--user", "0", pkg), RootArgv.pmClear(0, pkg))
        assertEquals(listOf("/system/bin/cmd", "package", "suspend", "--user", "0", pkg), RootArgv.pmSuspend(0, pkg))
        assertEquals(listOf("/system/bin/cmd", "package", "unsuspend", "--user", "0", pkg), RootArgv.pmUnsuspend(0, pkg))
        assertEquals(listOf("/system/bin/cmd", "package", "uninstall", "--user", "0", pkg), RootArgv.pmUninstall(0, pkg))
        assertEquals(listOf("/system/bin/cmd", "appops", "reset", "--user", "0", pkg), RootArgv.appopsReset(0, pkg))
        val component = "com.example.app/com.example.app.Main"
        assertEquals(
            listOf("/system/bin/cmd", "activity", "start", "--user", "0", "-n", component),
            RootArgv.amStartLauncher(0, pkg, "com.example.app.Main")
        )
        val nested = "com.example.app.Main${'$'}Inner"
        assertEquals(
            listOf("/system/bin/cmd", "activity", "start", "--user", "0", "-n", "$pkg/$nested"),
            RootArgv.amStartLauncher(0, pkg, nested)
        )
    }

    @Test fun `pm am and appops run cmd directly instead of their sh wrappers`() {
        val pkg = "com.example.app"
        val argvs = mapOf(
            "package" to listOf(
                RootArgv.pmInstall(0, "/data/local/tmp/base.apk", sdkInt = 34),
                RootArgv.pmInstallCreate(0, sdkInt = 34),
                RootArgv.pmInstallWrite("1", "base", "/data/local/tmp/base.apk"),
                RootArgv.pmInstallCommit("1"),
                RootArgv.pmInstallAbandon("1"),
                RootArgv.pmUninstall(0, pkg),
                RootArgv.pmClear(0, pkg),
                RootArgv.pmSuspend(0, pkg),
                RootArgv.pmUnsuspend(0, pkg),
            ),
            "activity" to listOf(
                RootArgv.amForceStop(0, pkg),
                RootArgv.amStartLauncher(0, pkg, "com.example.app.Main"),
            ),
            "appops" to listOf(RootArgv.appopsReset(0, pkg)),
        )
        argvs.forEach { (service, lists) ->
            lists.forEach { assertEquals(it.toString(), listOf("/system/bin/cmd", service), it.take(2)) }
        }
    }

    @Test fun `package commands refuse hostile package names`() {
        val builders: List<(String) -> List<String>> = listOf(
            { RootArgv.amForceStop(0, it) },
            { RootArgv.pmClear(0, it) },
            { RootArgv.pmSuspend(0, it) },
            { RootArgv.pmUnsuspend(0, it) },
            { RootArgv.pmUninstall(0, it) },
            { RootArgv.appopsReset(0, it) },
            { RootArgv.amStartLauncher(0, it, "com.example.app.Main") },
        )
        hostile.forEach { name ->
            builders.forEach { build ->
                assertThrows(name, IllegalArgumentException::class.java) { build(name) }
            }
        }
        (hostile + listOf(".MainActivity", "com.example..Main", "1Main", "")).forEach { className ->
            assertThrows(className, IllegalArgumentException::class.java) {
                RootArgv.amStartLauncher(0, "com.example.app", className)
            }
        }
    }

    @Test fun `pm install keeps a hostile apk file name as one argument`() {
        listOf("\$(touch x)", "`touch x`", "a\"b", "a'b", "a; touch x").forEach { name ->
            val path = "/data/user/0/app/cache/apk-1.tmp/$name.apk"
            val argv = RootArgv.pmInstall(0, path, sdkInt = 34)
            assertEquals(path, argv.last())
            assertEquals(1, argv.count { it.contains(name) })
        }
    }

    @Test fun `pm install options follow the sdk level`() {
        val path = "/data/local/tmp/base.apk"
        assertEquals(
            listOf("/system/bin/cmd", "package", "install", "--user", "0", "-r", "-t", "-d", path),
            RootArgv.pmInstall(0, path, sdkInt = 29)
        )
        assertEquals(
            listOf("/system/bin/cmd", "package", "install", "-i", "com.android.vending", "--user", "0", "-r", "-t", "-d", path),
            RootArgv.pmInstall(0, path, sdkInt = 33)
        )
        assertEquals(
            listOf(
                "/system/bin/cmd", "package", "install", "--bypass-low-target-sdk-block", "-i", "com.android.vending",
                "--user", "0", "-r", "-t", "-d", path
            ),
            RootArgv.pmInstall(0, path, sdkInt = 34)
        )
        assertEquals(
            listOf("/system/bin/cmd", "package", "install-create", "-i", "com.android.vending", "--user", "0", "-t"),
            RootArgv.pmInstallCreate(0, sdkInt = 31)
        )
    }

    @Test fun `apk paths with line breaks or relative form are refused`() {
        assertThrows(IllegalArgumentException::class.java) { RootArgv.pmInstall(0, "/tmp/a\nb.apk", 34) }
        assertThrows(IllegalArgumentException::class.java) { RootArgv.pmInstall(0, "-r.apk", 34) }
        assertThrows(IllegalArgumentException::class.java) {
            RootArgv.pmInstallWrite("12", "base", "/tmp/a\u0000.apk")
        }
    }

    @Test fun `install session ids must be numeric`() {
        assertEquals(
            listOf("/system/bin/cmd", "package", "install-write", "12", "split_1", "/tmp/\$(id).apk"),
            RootArgv.pmInstallWrite("12", "split_1", "/tmp/\$(id).apk")
        )
        assertEquals(listOf("/system/bin/cmd", "package", "install-commit", "12"), RootArgv.pmInstallCommit("12"))
        assertEquals(listOf("/system/bin/cmd", "package", "install-abandon", "12"), RootArgv.pmInstallAbandon("12"))
        listOf("12; id", "\$(id)", "", "1 2").forEach { id ->
            assertThrows(IllegalArgumentException::class.java) { RootArgv.pmInstallCommit(id) }
            assertThrows(IllegalArgumentException::class.java) { RootArgv.pmInstallAbandon(id) }
        }
    }

    @Test fun `session id is parsed from pm install-create output`() {
        assertEquals("1234", RootArgv.parseInstallSessionId("Success: created install session [1234]"))
        assertEquals("77", RootArgv.parseInstallSessionId("77\n"))
        assertNull(RootArgv.parseInstallSessionId("Error: java.lang.SecurityException"))
    }

    @Test fun `chcon argv puts the path last and refuses hostile input`() {
        val ctx = "u:object_r:app_data_file:s0:c512,c768"
        val path = "/data/media/0/\$(touch x)"
        assertEquals(listOf("/system/bin/chcon", "-hR", ctx, path), RootArgv.chcon(ctx, path, recursive = true))
        assertEquals(listOf("/system/bin/chcon", "-h", ctx, path), RootArgv.chcon(ctx, path, recursive = false))
        assertThrows(IllegalArgumentException::class.java) { RootArgv.chcon("-R", "/data/x", true) }
        assertThrows(IllegalArgumentException::class.java) { RootArgv.chcon(ctx, "relative", true) }
        assertThrows(IllegalArgumentException::class.java) { RootArgv.chcon(ctx, "/data/a\nb", true) }
        assertEquals(listOf("/system/bin/ls", "-Zd", path), RootArgv.lsContext(path))
    }

    @Test fun `chown argv does not follow links and puts the path last`() {
        val path = "/data/media/0/Android/data/\$(touch x)"
        assertEquals(listOf("/system/bin/chown", "-hR", "10123:10123", path), RootArgv.chown(10123, 10123, path))
        assertEquals(
            listOf("/system/bin/chown", "-h", "0:1078", path),
            RootArgv.chown(0, 1078, path, recursive = false)
        )
        assertFalse(RootArgv.chown(1, 1, path).any { it == "-L" || it == "-H" })
    }

    @Test fun `chown refuses negative ids and unsafe paths`() {
        assertThrows(IllegalArgumentException::class.java) { RootArgv.chown(-1, 1000, "/data/x") }
        assertThrows(IllegalArgumentException::class.java) { RootArgv.chown(1000, -1, "/data/x") }
        assertThrows(IllegalArgumentException::class.java) { RootArgv.chown(1000, 1000, "relative") }
        assertThrows(IllegalArgumentException::class.java) { RootArgv.chown(1000, 1000, "-R") }
        assertThrows(IllegalArgumentException::class.java) { RootArgv.chown(1000, 1000, "/data/a\nb") }
    }

    @Test fun `am start output with an Error line is rejected`() {
        assertFalse(
            RootArgv.amStartAccepted(
                "Error: Activity not started, unable to resolve Intent { act=android.intent.action.MAIN }"
            )
        )
        assertFalse(
            RootArgv.amStartAccepted(
                "Error type 3\nError: Activity class {com.example/com.example.Main} does not exist."
            )
        )
        assertFalse(
            RootArgv.amStartAccepted(
                "Starting: Intent { act=android.intent.action.MAIN }\n" +
                    "Error: Activity not started, unable to resolve Intent { act=android.intent.action.MAIN }"
            )
        )
        assertFalse(
            RootArgv.amStartAccepted(
                "Warning: Activity not started, its current task has been brought to the front\n" +
                    "Error: Activity not started, unable to resolve Intent { }"
            )
        )
    }

    @Test fun `am start Warning and Starting lines are accepted`() {
        assertTrue(
            RootArgv.amStartAccepted(
                "Warning: Activity not started, its current task has been brought to the front"
            )
        )
        assertTrue(RootArgv.amStartAccepted("Starting: Intent { act=android.intent.action.MAIN }"))
        assertTrue(RootArgv.amStartAccepted("Starting: Intent { cmp=com.example/.ErrorActivity }"))
        assertTrue(RootArgv.amStartAccepted(""))
    }

    @Test fun `suspend output confirms only the target package`() {
        val pkg = "com.example.app"
        assertTrue(RootArgv.suspendConfirmed("Package $pkg new suspended state: true", pkg))
        assertTrue(RootArgv.suspendConfirmed("  Package $pkg new suspended state: true\n", pkg))
        assertFalse(RootArgv.suspendConfirmed("Package $pkg new suspended state: false", pkg))
        assertFalse(RootArgv.suspendConfirmed("", pkg))
        assertFalse(RootArgv.suspendConfirmed("Success", pkg))
        assertFalse(
            RootArgv.suspendConfirmed("Package com.other.app new suspended state: true", pkg)
        )
        assertFalse(
            RootArgv.suspendConfirmed("Package com.example.app.extra new suspended state: true", pkg)
        )
        assertFalse(
            RootArgv.suspendConfirmed("Package com.example.app2 new suspended state: true", pkg)
        )
        assertFalse(
            RootArgv.suspendConfirmed("Package com.example new suspended state: true", pkg)
        )
        assertFalse(
            RootArgv.suspendConfirmed("Package $pkg new suspended state: true", "com.example")
        )
        assertFalse(
            RootArgv.suspendConfirmed(
                "Package $pkg new suspended state: true\nPackage $pkg new suspended state: false",
                pkg
            )
        )
        assertTrue(
            RootArgv.suspendConfirmed(
                "Package com.other.app new suspended state: false\nPackage $pkg new suspended state: true",
                pkg
            )
        )
    }

    @Test fun `ls -Zd output yields the context column`() {
        assertEquals(
            "u:object_r:app_data_file:s0:c512,c768",
            RootArgv.parseLsContext("u:object_r:app_data_file:s0:c512,c768 /data/user/0/com.example\n")
        )
        assertNull(RootArgv.parseLsContext("ls: /nope: No such file or directory"))
        assertNull(RootArgv.parseLsContext(""))
    }

    // ---------- RootCommand ----------

    @Test fun `RootCommand passes hostile arguments without a shell`() {
        val dir = Files.createTempDirectory("rootcommand").toFile()
        try {
            val marker = File(dir, "x")
            val args = listOf("\$(touch ${marker.path})", "`touch ${marker.path}`", "a\"b", "a'b", "a; touch ${marker.path}")
            val result = RootCommand.run(listOf("printf", "%s\\n") + args, timeoutSeconds = 10)
            assertTrue(result.output, result.isSuccess)
            assertEquals(args, result.output.split('\n'))
            assertFalse(marker.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `RootCommand refuses arguments with line breaks`() {
        assertThrows(IllegalArgumentException::class.java) {
            RootCommand.run(listOf("printf", "a\nb"), timeoutSeconds = 10)
        }
    }

    @Test fun `RootCommand reports exit code and output`() {
        val result = RootCommand.run(listOf("sh", "-c", "echo out; echo err >&2; exit 3"), timeoutSeconds = 10)
        assertEquals(3, result.code)
        assertTrue(result.output.contains("out"))
        assertTrue(result.output.contains("err"))
    }
}
