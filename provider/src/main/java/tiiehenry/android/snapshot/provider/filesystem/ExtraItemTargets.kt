package tiiehenry.android.snapshot.provider.filesystem

/**
 * Path domain of extra items, `docs/decisions/extra-item-restore-target.md`.
 *
 * A path is split into components, then mapped through [ALIASES] to either the shared storage of
 * a user or a `user` / `user_de` directory. Anything the table does not map is outside.
 *
 * - [check] is the per-package rule used when making, restoring and editing an extra item.
 * - [checkExtractionTarget] is the package-agnostic rule of the root extraction entry, which
 *   knows neither the restored package nor the group user. It is the union of [check] over every
 *   user and package, plus the extraction scratch directories that sit beside a package directory.
 *
 * Neither resolves symlinks; the root side applies [checkExtractionTarget] to the resolved path too.
 */
object ExtraItemTargets {

    enum class Rejection {
        /** Not absolute, contains NUL, or has a `.` / `..` component. */
        MALFORMED,
        /** Not under any prefix of the alias table. */
        OUTSIDE_DOMAIN,
        /** Shared storage or private directory of a user other than the group user. */
        OTHER_USER,
        /** Shared storage root, `Android`, or `Android/data|obb|media` itself. */
        STORAGE_CONTAINER,
        /** `Android/data|obb/<x>` or a private directory of a package other than the target. */
        OTHER_PACKAGE,
        /** The `user` / `user_de` directory of the package itself, or the per-user directory above it. */
        PACKAGE_DIR,
        /** Equal to, or an ancestor of, the archive directory being made or restored. */
        ARCHIVE_ANCESTOR,
    }

    private enum class Area { SHARED, USER, USER_DE }

    private class Location(val area: Area, val userId: Int, val rest: List<String>) {
        /** Shared storage is case-insensitive (casefolded `/data/media`). */
        fun key(): List<String> = listOf(area.name, userId.toString()) +
            if (area == Area.SHARED) rest.map { it.lowercase() } else rest
    }

    /** Without a user slot or [fixedUser], the alias stands for the group user (`/sdcard`). */
    private class Alias(val prefix: List<String>, val userSlot: Boolean, val fixedUser: Int?, val area: Area)

    private val ALIASES = listOf(
        Alias(listOf("storage", "emulated"), userSlot = true, fixedUser = null, area = Area.SHARED),
        Alias(listOf("data", "media"), userSlot = true, fixedUser = null, area = Area.SHARED),
        Alias(listOf("sdcard"), userSlot = false, fixedUser = null, area = Area.SHARED),
        Alias(listOf("storage", "self", "primary"), userSlot = false, fixedUser = 0, area = Area.SHARED),
        Alias(listOf("data", "user"), userSlot = true, fixedUser = null, area = Area.USER),
        Alias(listOf("data", "user_de"), userSlot = true, fixedUser = null, area = Area.USER_DE),
        Alias(listOf("data", "data"), userSlot = false, fixedUser = 0, area = Area.USER),
    )

    private val STORAGE_CONTAINERS = setOf("data", "obb", "media")
    private val PER_PACKAGE_CONTAINERS = setOf("data", "obb")

    /**
     * @param userId the group user; shared storage and private directories must belong to it.
     * @param packageName the package whose `Android/data|obb` and private directories are allowed.
     * @param archiveDir the snapshot directory being made or restored; the path may not contain it.
     * @return null when [path] is inside the domain.
     */
    fun check(path: String, userId: Int, packageName: String, archiveDir: String? = null): Rejection? {
        val parts = components(path) ?: return Rejection.MALFORMED
        val location = locate(parts, sdcardUser = userId) ?: return Rejection.OUTSIDE_DOMAIN
        if (location.userId != userId) return Rejection.OTHER_USER
        val rest = location.rest
        when (location.area) {
            Area.SHARED -> {
                storageContainer(rest)?.let { return it }
                if (rest.size >= 3 && rest[1].lowercase() in PER_PACKAGE_CONTAINERS &&
                    !rest[2].equals(packageName, ignoreCase = true)
                ) return Rejection.OTHER_PACKAGE
            }
            Area.USER, Area.USER_DE -> {
                if (rest.isEmpty()) return Rejection.PACKAGE_DIR
                if (packageName.isEmpty() || rest[0] != packageName) return Rejection.OTHER_PACKAGE
                if (rest.size == 1) return Rejection.PACKAGE_DIR
            }
        }
        if (archiveDir != null && containsOrEquals(location, archiveDir, userId)) {
            return Rejection.ARCHIVE_ANCESTOR
        }
        return null
    }

    /** @return null when the root extraction entry may write into [path]. */
    fun checkExtractionTarget(path: String): Rejection? {
        val parts = components(path) ?: return Rejection.MALFORMED
        val location = locate(parts, sdcardUser = null) ?: return Rejection.OUTSIDE_DOMAIN
        return when (location.area) {
            Area.SHARED -> storageContainer(location.rest)
            Area.USER, Area.USER_DE -> if (location.rest.isEmpty()) Rejection.PACKAGE_DIR else null
        }
    }

    private fun storageContainer(rest: List<String>): Rejection? {
        if (rest.isEmpty()) return Rejection.STORAGE_CONTAINER
        if (!rest[0].equals("Android", ignoreCase = true)) return null
        if (rest.size == 1) return Rejection.STORAGE_CONTAINER
        if (rest.size == 2 && rest[1].lowercase() in STORAGE_CONTAINERS) return Rejection.STORAGE_CONTAINER
        return null
    }

    private fun containsOrEquals(location: Location, archiveDir: String, userId: Int): Boolean {
        val archiveParts = components(archiveDir) ?: return false
        val archiveLocation = locate(archiveParts, sdcardUser = userId) ?: return false
        return startsWith(archiveLocation.key(), location.key())
    }

    private fun startsWith(whole: List<String>, prefix: List<String>): Boolean =
        prefix.size <= whole.size && whole.subList(0, prefix.size) == prefix

    /**
     * @param sdcardUser the user `/sdcard` stands for; null when any user is acceptable.
     */
    private fun locate(parts: List<String>, sdcardUser: Int?): Location? {
        for (alias in ALIASES) {
            if (!startsWith(parts, alias.prefix)) continue
            var index = alias.prefix.size
            val user = when {
                alias.userSlot -> parseUser(parts.getOrNull(index++)) ?: return null
                alias.fixedUser != null -> alias.fixedUser
                else -> sdcardUser ?: ANY_USER
            }
            return Location(alias.area, user, parts.subList(index, parts.size))
        }
        return null
    }

    private const val ANY_USER = -1

    private fun parseUser(part: String?): Int? {
        val user = part?.toIntOrNull() ?: return null
        return user.takeIf { it >= 0 && it.toString() == part }
    }

    /**
     * Drops empty components only. `.` and `..` are refused rather than folded: the kernel resolves
     * `..` after following symlinks, so a lexical fold could approve a different file than root opens.
     */
    private fun components(path: String): List<String>? {
        if (!path.startsWith("/") || path.contains('\u0000')) return null
        val parts = path.split('/').filter { it.isNotEmpty() }
        return parts.takeIf { it.none { part -> part == "." || part == ".." } }
    }
}
