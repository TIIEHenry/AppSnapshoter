package tiiehenry.android.app.snapshot.archive.restore

import android.util.Log
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.provider.filesystem.ExtractScratchNames

/**
 * Removes the `.{package}.extract-{uuid}` directories an interrupted data restore leaves next to the
 * data directories (AS-38). Callers hold the swept app's package lock, or the global batch lock for
 * a sweep of every app, so no restore is extracting into a directory being deleted. The root side
 * checks the name and the extraction domain again.
 */
internal object ExtractScratchSweeper {
    private const val TAG = "ExtractScratchSweeper"
    private val USER_ROOTS = listOf("/data/user", "/data/user_de")

    /** Parents of every data directory (`user`, `user_de`, `data`, `obb`, `media`) of [userId]'s apps. */
    fun parents(userId: Int): List<String> = listOf(
        "/data/user/$userId",
        "/data/user_de/$userId",
        "/data/media/$userId/Android/data",
        "/data/media/$userId/Android/obb",
        "/data/media/$userId/Android/media",
    )

    /** Leftover names among [names]; a null [packageName] takes every package's. */
    fun leftovers(names: List<String>, packageName: String?): List<String> = names.filter { name ->
        val owner = ExtractScratchNames.leftoverOwner(name)
        owner != null && (packageName == null || owner == packageName)
    }

    /** User ids among the entries of `/data/user` and `/data/user_de`. */
    fun userIds(names: List<String>): List<Int> =
        names.mapNotNull { name -> name.toIntOrNull()?.takeIf { it >= 0 && it.toString() == name } }.distinct()

    class Outcome(val deleted: List<String>, val failed: List<String>)

    /** A parent that cannot be listed is skipped. */
    fun sweep(
        parents: List<String>,
        packageName: String?,
        listDir: (String) -> List<String>?,
        delete: (String) -> Boolean,
    ): Outcome {
        val deleted = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (parent in parents) {
            val names = try { listDir(parent) } catch (_: Exception) { null } ?: continue
            for (path in leftovers(names, packageName).map { "$parent/$it" }) {
                if (try { delete(path) } catch (_: Exception) { false }) deleted += path else failed += path
            }
        }
        return Outcome(deleted, failed)
    }

    fun sweepPackage(fs: IFileSystem, userId: Int, packageName: String): Outcome =
        sweep(parents(userId), packageName, fs::listDirOrNull, fs::deleteExtractScratch).also(::log)

    fun sweepAll(fs: IFileSystem): Outcome {
        val users = userIds(USER_ROOTS.flatMap { root ->
            try { fs.listDirOrNull(root) } catch (_: Exception) { null }.orEmpty()
        })
        return sweep(users.flatMap(::parents), null, fs::listDirOrNull, fs::deleteExtractScratch).also(::log)
    }

    private fun log(outcome: Outcome) {
        if (outcome.deleted.isNotEmpty()) Log.i(TAG, "Deleted leftover extraction directories: ${outcome.deleted}")
        if (outcome.failed.isNotEmpty()) Log.w(TAG, "Could not delete: ${outcome.failed}")
    }
}
