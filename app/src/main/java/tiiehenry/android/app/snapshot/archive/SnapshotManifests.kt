package tiiehenry.android.app.snapshot.archive

import com.alibaba.fastjson2.JSON
import com.alibaba.fastjson2.JSONObject
import com.alibaba.fastjson2.JSONWriter
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.group.GroupLog
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import java.nio.file.Paths

/**
 * The only writer of a committed `meta-info.json`. Callers hold the package op.
 *
 * An update patches the parsed JSON object rather than re-serializing [MetaInfo], so
 * fields this version does not model survive. A manifest whose [FORMAT_VERSION] is
 * higher than ours is never rewritten ([ManifestUpdate.NewerFormat]).
 *
 * [IFileSystem.move] does not replace an existing target, so the swap is
 * manifest → [BACKUP_NAME], [TEMP_NAME] → manifest, then the backup is deleted.
 * [recover] puts the backup back when a crash left no manifest.
 */
object SnapshotManifests {
    /** Written into every new manifest; manifests without the field are version 0. */
    const val FORMAT_VERSION = 1
    const val KEY_FORMAT_VERSION = "formatVersion"
    const val KEY_LOCKED = "locked"
    const val TEMP_NAME = "meta-info.json.tmp"
    const val BACKUP_NAME = "meta-info.json.bak"

    fun canRewrite(formatVersion: Int): Boolean = formatVersion <= FORMAT_VERSION

    fun setLocked(fs: IFileSystem, archiveDir: String, locked: Boolean): ManifestUpdate =
        update(fs, archiveDir) { it[KEY_LOCKED] = locked }

    internal fun update(fs: IFileSystem, archiveDir: String, patch: (JSONObject) -> Unit): ManifestUpdate {
        val manifest = child(archiveDir, MetaInfoHelper.META_INFO_FILE_NAME)
        val temp = child(archiveDir, TEMP_NAME)
        val backup = child(archiveDir, BACKUP_NAME)
        return try {
            recover(fs, archiveDir)
            val json = JSON.parseObject(MetaInfoHelper.readText(fs, manifest))
                ?: return ManifestUpdate.Failed
            val version = json.getIntValue(KEY_FORMAT_VERSION)
            if (!canRewrite(version)) return ManifestUpdate.NewerFormat(version)
            patch(json)
            val text = json.toJSONString(JSONWriter.Feature.PrettyFormat)
            val updated = JSON.parseObject(text, MetaInfo::class.java) ?: return ManifestUpdate.Failed
            if (fs.fileType(temp) != IFileType.TYPE_NONE && !fs.delete(temp)) return ManifestUpdate.Failed
            MetaInfoHelper.writeText(fs, temp, text)
            if (MetaInfoHelper.readText(fs, temp) != text || !fs.move(manifest, backup)) {
                fs.delete(temp)
                return ManifestUpdate.Failed
            }
            if (!fs.move(temp, manifest)) {
                recover(fs, archiveDir)
                return ManifestUpdate.Failed
            }
            fs.delete(backup)
            ManifestUpdate.Updated(updated)
        } catch (e: Exception) {
            GroupLog.e("SnapshotManifests", "manifest update failed: $archiveDir", e)
            runCatching { recover(fs, archiveDir) }
            ManifestUpdate.Failed
        }
    }

    /**
     * Restores [BACKUP_NAME] when the manifest is missing, then drops a leftover temp file,
     * and the backup once the manifest parses.
     * @return false when the directory still has no committed manifest
     */
    fun recover(fs: IFileSystem, archiveDir: String): Boolean {
        val manifest = child(archiveDir, MetaInfoHelper.META_INFO_FILE_NAME)
        val temp = child(archiveDir, TEMP_NAME)
        val backup = child(archiveDir, BACKUP_NAME)
        if (fs.fileType(manifest) == IFileType.TYPE_NONE && fs.fileType(backup) == IFileType.TYPE_FILE) {
            if (!fs.move(backup, manifest)) return false
        }
        if (fs.fileType(manifest) != IFileType.TYPE_FILE) return false
        if (fs.fileType(temp) == IFileType.TYPE_FILE) fs.delete(temp)
        if (fs.fileType(backup) == IFileType.TYPE_FILE && parseOrNull(fs, manifest) != null) {
            fs.delete(backup)
        }
        return true
    }

    /**
     * `locked` as it is on disk now, read from the manifest or, when an interrupted update left
     * none, from [BACKUP_NAME]. Null when neither parses. Callers hold the package op.
     */
    fun lockedOnDisk(fs: IFileSystem, archiveDir: String): Boolean? {
        val manifest = child(archiveDir, MetaInfoHelper.META_INFO_FILE_NAME)
        val path = if (fs.fileType(manifest) == IFileType.TYPE_FILE) manifest else child(archiveDir, BACKUP_NAME)
        if (fs.fileType(path) != IFileType.TYPE_FILE) return null
        return parseOrNull(fs, path)?.isLocked
    }

    internal fun parseOrNull(fs: IFileSystem, path: String): MetaInfo? = try {
        JSON.parseObject(MetaInfoHelper.readText(fs, path), MetaInfo::class.java)
    } catch (_: Exception) {
        null
    }

    private fun child(dir: String, name: String): String = Paths.get(dir, name).toString()
}

sealed interface ManifestUpdate {
    data class Updated(val meta: MetaInfo) : ManifestUpdate
    /** Written by a newer app version; left untouched. */
    data class NewerFormat(val formatVersion: Int) : ManifestUpdate
    data object Failed : ManifestUpdate
}
