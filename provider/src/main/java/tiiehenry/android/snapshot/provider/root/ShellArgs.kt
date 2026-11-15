package tiiehenry.android.snapshot.provider.root

/**
 * Snapshot contents (tar member names, meta paths, package names) are untrusted.
 * Root commands take them as argv elements; this object covers the cases that
 * still need a string for `sh`.
 */
internal object ShellArgs {

    /** Rejects NUL, CR and LF: `sh` reads one command per line, and exec cannot carry NUL. */
    fun requireSafe(arg: String): String {
        require(arg.none { it == '\u0000' || it == '\n' || it == '\r' }) {
            "Argument contains a line break or NUL: ${arg.replace("\u0000", "\\0").replace("\n", "\\n").replace("\r", "\\r")}"
        }
        return arg
    }

    /** Single-quotes [arg] for POSIX `sh`; inside single quotes only `'` itself is special. */
    fun quote(arg: String): String = "'" + requireSafe(arg).replace("'", "'\\''") + "'"

    fun join(args: List<String>): String = args.joinToString(" ") { quote(it) }

    fun requireAbsolutePath(path: String): String {
        requireSafe(path)
        require(path.startsWith("/")) { "Path must be absolute: $path" }
        return path
    }
}

internal object PackageNames {
    private val PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")

    fun isValid(name: String?): Boolean = name != null && PATTERN.matches(name)

    fun require(name: String?): String {
        require(isValid(name)) { "Invalid package name: $name" }
        return name!!
    }
}

/** Binary Java class name. `$` is allowed so nested classes (`Outer$Inner`) pass. */
internal object JavaClassNames {
    fun isValid(name: String?): Boolean {
        if (name.isNullOrEmpty()) return false
        return name.split('.').all { segment ->
            segment.isNotEmpty() &&
                Character.isJavaIdentifierStart(segment[0]) &&
                segment.all { Character.isJavaIdentifierPart(it) }
        }
    }

    fun require(name: String?): String {
        require(isValid(name)) { "Invalid class name: $name" }
        return name!!
    }
}

internal object SecurityContexts {
    // user:role:type[:level]; the level may hold ',', '.', '-' and more ':' (s0:c512,c768).
    private val PATTERN = Regex("[A-Za-z0-9_]+:[A-Za-z0-9_]+:[A-Za-z0-9_]+(:[A-Za-z0-9_.,:\\-]+)?")

    fun isValid(context: String?): Boolean = context != null && PATTERN.matches(context)

    fun require(context: String?): String {
        require(isValid(context)) { "Invalid SELinux context: $context" }
        return context!!
    }
}
