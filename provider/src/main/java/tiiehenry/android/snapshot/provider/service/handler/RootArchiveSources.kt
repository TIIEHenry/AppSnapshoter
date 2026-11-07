package tiiehenry.android.snapshot.provider.service.handler

import tiiehenry.android.snapshot.provider.filesystem.ExtraItemTargets
import java.io.File

/**
 * What the root create shape (`tar -cpf -`) may read: the extraction domain
 * ([ExtraItemTargets.checkExtractionTarget], i.e. data, external data, OBB, media and extra items
 * of every user and package) plus installed APK files. Lexical only; see [RootArchiveSources].
 */
internal object ArchiveSourceDomain {
    private val APK_ROOTS = listOf(
        listOf("data", "app"),
        listOf("system"),
        listOf("system_ext"),
        listOf("product"),
        listOf("vendor"),
        listOf("odm"),
        listOf("oem"),
    )

    /** @return null when tar may archive [path], otherwise why not. */
    fun check(path: String): String? {
        val outside = ExtraItemTargets.checkExtractionTarget(path) ?: return null
        return if (isInstalledApk(path)) null else outside.name
    }

    /** A `.apk` file below a package install root, including adopted storage `/mnt/expand/<uuid>/app`. */
    private fun isInstalledApk(path: String): Boolean {
        if (!path.startsWith("/") || path.contains('\u0000')) return false
        val parts = path.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.any { it == "." || it == ".." }) return false
        if (!parts.last().endsWith(".apk")) return false
        val rootSize = APK_ROOTS.firstOrNull { root -> parts.take(root.size) == root }?.size
            ?: 4.takeIf { parts.size > 4 && parts[0] == "mnt" && parts[1] == "expand" && parts[3] == "app" }
            ?: return false
        return parts.size > rootSize
    }
}

/**
 * Root-side check of what a create argv makes tar read. Both the member path as given and the
 * path tar actually opens (symlinks resolved as in [TarCreateMember.followsLast]) must pass
 * [ArchiveSourceDomain.check].
 *
 * @param resolve canonical path of a possibly missing file; follows every symlink that exists.
 */
internal class RootArchiveSources(
    private val resolve: (String) -> String = { File(it).canonicalPath },
) {
    /** @throws IllegalArgumentException naming the member and why it is refused. */
    fun require(member: TarCreateMember) {
        val path = member.path
        ArchiveSourceDomain.check(path)?.let { throw IllegalArgumentException("tar source $path: $it") }
        val resolved = try {
            if (member.followsLast) resolve(path) else resolveParent(path, resolve)
        } catch (e: Exception) {
            throw IllegalArgumentException("tar source $path cannot be resolved: ${e.message}")
        }
        ArchiveSourceDomain.check(resolved)?.let {
            throw IllegalArgumentException("tar source $path resolves to $resolved: $it")
        }
    }
}
