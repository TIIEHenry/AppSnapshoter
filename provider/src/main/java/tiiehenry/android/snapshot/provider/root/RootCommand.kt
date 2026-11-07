package tiiehenry.android.snapshot.provider.root

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal data class CommandResult(val code: Int, val output: String) {
    val isSuccess: Boolean get() = code == 0
}

/**
 * Runs an argv list with [ProcessBuilder] in the calling process. In the root
 * service that process is uid 0 already, so no `su` and no shell is involved.
 */
internal object RootCommand {
    private const val READER_JOIN_MS = 5_000L
    private const val KILL_WAIT_SECONDS = 2L

    fun run(argv: List<String>, timeoutSeconds: Long = 60): CommandResult {
        require(argv.isNotEmpty()) { "Empty argv" }
        argv.forEach { ShellArgs.requireSafe(it) }
        val process = ProcessBuilder(argv)
            .redirectErrorStream(true)
            .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
            .start()
        val output = StringBuilder()
        val reader = thread(name = "root-command-output", isDaemon = true) {
            runCatching {
                process.inputStream.bufferedReader().use { output.append(it.readText()) }
            }
        }
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor(KILL_WAIT_SECONDS, TimeUnit.SECONDS)
            reader.join(READER_JOIN_MS)
            // Killing the client does not undo work it already handed to system_server.
            return CommandResult(
                -1,
                "Timed out after ${timeoutSeconds}s, the operation may still be running: " +
                    argv.take(2).joinToString(" ")
            )
        }
        reader.join(READER_JOIN_MS)
        return CommandResult(process.exitValue(), output.toString().trimEnd())
    }
}
