package tiiehenry.android.snapshot.provider.filesystem

import java.io.File

/**
 * argv[0] from the existing tar builders is the word `tar`. The executable
 * path replaces it; every later argument, including `-C` and `--add-file=`,
 * stays in order.
 */
internal fun tarCliCommand(executable: String, argv: Array<String>): List<String> {
    val command = ArrayList<String>(argv.size + 1)
    command.add(executable)
    val start = if (argv.firstOrNull() == "tar") 1 else 0
    for (index in start until argv.size) command.add(argv[index])
    return command
}

/**
 * Only an extracted `libtar-cli.so` can be exec'd. A `base.apk!/lib/...` path
 * is inside the zip, and app-private directories are noexec.
 */
internal fun resolveExtractedTarCli(nativeLibraryDir: String): String? {
    if (nativeLibraryDir.isEmpty() || '!' in nativeLibraryDir) return null
    val cli = File(nativeLibraryDir, "libtar-cli.so")
    return if (cli.isFile && cli.canExecute()) cli.absolutePath else null
}
