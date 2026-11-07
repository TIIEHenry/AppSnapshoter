package tiiehenry.android.snapshot.provider.service.handler

/**
 * The only argv shapes the root process hands to GNU tar:
 *
 * - create: `tar -cpf - [-C <abs>] [--exclude=<pattern>] [-X <abs>] [--add-file=<name>] [-- <name>...]`
 * - extract: `tar -xpf - [-C <abs>]`
 *
 * GNU tar can run programs (`-I`, `--use-compress-program`, `--to-command`,
 * `--checkpoint-action=exec`, `-F`/`--info-script`, `--rsh-command`, and a
 * `host:path` archive), so everything outside this list is rejected rather
 * than filtered. Option values and names after `--` are single argv elements
 * that tar never parses as options.
 */
internal object TarArgvValidator {
    private const val ADD_FILE = "--add-file="
    private const val EXCLUDE = "--exclude="
    private val CLUSTER_LETTERS = setOf('c', 'x', 'p', 'f')

    private enum class Mode { CREATE, EXTRACT }

    /** @throws IllegalArgumentException naming the first argument that is not allowed. */
    fun require(argv: Array<String>) {
        require(argv.size >= 3 && argv[0] == "tar") { "tar argv must be: tar <mode> - ...: ${argv.toList()}" }
        val mode = modeOf(argv[1])
        require(argv[2] == "-") { "tar archive must be - (stdin/stdout): ${argv[2]}" }
        var index = 3
        var namesOnly = false
        while (index < argv.size) {
            val arg = argv[index]
            when {
                namesOnly -> require(arg.isNotEmpty()) { "Empty tar member name" }
                arg == "-C" -> requireAbsolute("-C", argv.getOrNull(++index))
                mode == Mode.CREATE && arg == "-X" -> requireAbsolute("-X", argv.getOrNull(++index))
                mode == Mode.CREATE && arg.startsWith(EXCLUDE) -> Unit
                mode == Mode.CREATE && arg.startsWith(ADD_FILE) ->
                    require(arg.length > ADD_FILE.length) { "Empty $ADD_FILE" }
                mode == Mode.CREATE && arg == "--" -> namesOnly = true
                else -> throw IllegalArgumentException("tar argument not allowed: $arg")
            }
            index++
        }
    }

    /** One short cluster: exactly one of c/x, optional p, and f last so the next element is the archive. */
    private fun modeOf(cluster: String): Mode {
        val letters = cluster.removePrefix("-")
        val valid = cluster.startsWith("-") && !cluster.startsWith("--") &&
            letters.isNotEmpty() && letters.last() == 'f' &&
            letters.all { it in CLUSTER_LETTERS } &&
            letters.toSet().size == letters.length &&
            ('c' in letters) != ('x' in letters)
        require(valid) { "tar mode not allowed: $cluster" }
        return if ('c' in cluster) Mode.CREATE else Mode.EXTRACT
    }

    private fun requireAbsolute(option: String, value: String?) {
        require(value != null && value.startsWith("/")) { "tar $option needs an absolute path: $value" }
    }
}
