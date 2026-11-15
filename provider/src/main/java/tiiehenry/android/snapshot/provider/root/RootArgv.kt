package tiiehenry.android.snapshot.provider.root

import android.os.Build

/**
 * argv for the commands the root process runs. Every list goes to
 * [RootCommand.run], never to a shell, so caller strings stay one argument each.
 */
internal object RootArgv {
    // pm, am and appops are sh wrappers ending in a non-exec `cmd <service> "$@"`;
    // killing the wrapper on timeout would orphan the cmd child, so cmd is run directly.
    private const val CMD = "/system/bin/cmd"
    private val PM = listOf(CMD, "package")
    private val AM = listOf(CMD, "activity")
    private val APPOPS = listOf(CMD, "appops")
    private const val CHCON = "/system/bin/chcon"
    private const val CHOWN = "/system/bin/chown"
    private const val LS = "/system/bin/ls"

    private const val INSTALLER = "com.android.vending"
    private val SESSION_ID = Regex("\\d+")

    private fun installerOptions(sdkInt: Int): List<String> = when {
        sdkInt < Build.VERSION_CODES.R -> emptyList()
        sdkInt <= Build.VERSION_CODES.TIRAMISU -> listOf("-i", INSTALLER)
        else -> listOf("--bypass-low-target-sdk-block", "-i", INSTALLER)
    }

    fun pmInstall(userId: Int, apkPath: String, sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        PM + "install" + installerOptions(sdkInt) +
            listOf("--user", userId.toString(), "-r", "-t", "-d", ShellArgs.requireAbsolutePath(apkPath))

    fun pmInstallCreate(userId: Int, sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        PM + "install-create" + installerOptions(sdkInt) +
            listOf("--user", userId.toString(), "-t")

    fun pmInstallWrite(sessionId: String, splitName: String, apkPath: String): List<String> =
        PM + listOf(
            "install-write",
            requireSessionId(sessionId),
            ShellArgs.requireSafe(splitName),
            ShellArgs.requireAbsolutePath(apkPath)
        )

    fun pmInstallCommit(sessionId: String): List<String> =
        PM + listOf("install-commit", requireSessionId(sessionId))

    fun pmInstallAbandon(sessionId: String): List<String> =
        PM + listOf("install-abandon", requireSessionId(sessionId))

    fun pmUninstall(userId: Int, packageName: String): List<String> =
        PM + listOf("uninstall", "--user", userId.toString(), PackageNames.require(packageName))

    fun pmClear(userId: Int, packageName: String): List<String> =
        PM + listOf("clear", "--user", userId.toString(), PackageNames.require(packageName))

    fun pmSuspend(userId: Int, packageName: String): List<String> =
        PM + listOf("suspend", "--user", userId.toString(), PackageNames.require(packageName))

    fun pmUnsuspend(userId: Int, packageName: String): List<String> =
        PM + listOf("unsuspend", "--user", userId.toString(), PackageNames.require(packageName))

    fun amForceStop(userId: Int, packageName: String): List<String> =
        AM + listOf("force-stop", "--user", userId.toString(), PackageNames.require(packageName))

    fun amStartLauncher(userId: Int, packageName: String, className: String): List<String> {
        val pkg = PackageNames.require(packageName)
        val cls = JavaClassNames.require(className)
        return AM + listOf("start", "--user", userId.toString(), "-n", "$pkg/$cls")
    }

    /** True when no line starts with `Error`. A `Warning:` line is still success. */
    fun amStartAccepted(output: String): Boolean =
        output.lineSequence().none { it.trimStart().startsWith("Error") }

    /**
     * `cmd package suspend` prints this line and exits 0 even when the system
     * refused. True only for an exact `Package <name> new suspended state: true`.
     */
    fun suspendConfirmed(output: String, packageName: String): Boolean {
        val marker = "Package $packageName new suspended state: "
        var confirmed = false
        for (line in output.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith(marker)) continue
            when (trimmed.removePrefix(marker)) {
                "true" -> confirmed = true
                else -> return false
            }
        }
        return confirmed
    }

    fun appopsReset(userId: Int, packageName: String): List<String> =
        APPOPS + listOf("reset", "--user", userId.toString(), PackageNames.require(packageName))

    /** `-h` relabels a symlink itself; with `-R` symlinks inside the tree are not followed either. */
    fun chcon(context: String, path: String, recursive: Boolean): List<String> =
        listOf(CHCON, if (recursive) "-hR" else "-h", SecurityContexts.require(context), ShellArgs.requireAbsolutePath(path))

    /** Same link rules as [chcon]; toybox walks raw name bytes, so non-UTF-8 names keep working. */
    fun chown(uid: Int, gid: Int, path: String, recursive: Boolean = true): List<String> {
        require(uid >= 0 && gid >= 0) { "Invalid owner: $uid:$gid" }
        return listOf(CHOWN, if (recursive) "-hR" else "-h", "$uid:$gid", ShellArgs.requireAbsolutePath(path))
    }

    fun lsContext(path: String): List<String> =
        listOf(LS, "-Zd", ShellArgs.requireAbsolutePath(path))

    /** `pm install-create` prints `Success: created install session [123]`. */
    fun parseInstallSessionId(output: String): String? {
        Regex("\\[(\\d+)]").find(output)?.groupValues?.get(1)?.let { return it }
        return output.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }
    }

    /** First field of `ls -Zd` output, the context column. */
    fun parseLsContext(output: String): String? {
        val fields = output.lineSequence().firstOrNull { it.isNotBlank() }
            ?.trim()?.split(Regex("\\s+")) ?: return null
        if (fields.size < 2) return null
        return fields[0].takeIf { SecurityContexts.isValid(it) }
    }

    private fun requireSessionId(sessionId: String): String {
        require(SESSION_ID.matches(sessionId)) { "Invalid install session id: $sessionId" }
        return sessionId
    }
}
