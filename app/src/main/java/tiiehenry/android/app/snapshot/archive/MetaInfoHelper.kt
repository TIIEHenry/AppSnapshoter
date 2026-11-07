package tiiehenry.android.app.snapshot.archive

import android.os.ParcelFileDescriptor
import com.alibaba.fastjson2.JSON
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPermission
import tiiehenry.android.app.snapshot.utils.JsonUtils
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import java.io.File
import java.io.IOException
import java.nio.file.Paths

/**
 * MetaInfo 操作辅助类
 * 提供读取和写入 meta-info.json 文件的便捷方法
 *
 * 描述文件和载荷一样经 [IFileSystem] 读写：分组目录可能只有 Root 服务可读写，
 * 应用进程自己的 POSIX 权限不能作为前提。
 */
object MetaInfoHelper {

    const val META_INFO_FILE_NAME = "meta-info.json"
    const val PENDING_META_INFO_FILE_NAME = "meta-info.pending.json"
    const val PERMISSIONS_FILE_NAME = "permissions.json"
    const val DATA_ITEM_FILE_EXTENSION = ".json"

    /** [MetaInfo.getSsaidState] / [MetaInfo.getPermissionsState]: read and stored. */
    const val SIDE_STATE_SAVED = "saved"
    /** [MetaInfo.getSsaidState]: read succeeded and the app has no SSAID. */
    const val SIDE_STATE_NONE = "none"
    /** Reading failed during backup, so the snapshot holds nothing for this state. */
    const val SIDE_STATE_READ_FAILED = "read_failed"

    internal var readText: (IFileSystem, String) -> String = ::readTextThroughFs
    internal var writeText: (IFileSystem, String, String) -> Unit = ::writeTextThroughFs

    internal fun resetTextIo() {
        readText = ::readTextThroughFs
        writeText = ::writeTextThroughFs
    }

    /** Resolve the shared APK this manifest identifies; see [SharedApks]. */
    fun readSharedApkDataItem(fs: IFileSystem, metaInfo: MetaInfo, packageDir: String): MetaDataItem? = try {
        readDataItemSafe(
            fs,
            SharedApks.descriptorName(metaInfo.packageInfo),
            SharedApks.dir(packageDir, metaInfo.packageInfo.versionCode)
        )?.also { it.name = "apk" }
    } catch (_: Exception) {
        null
    }

    fun writePendingMetaInfo(fs: IFileSystem, metaInfo: MetaInfo, archiveDir: String) {
        writeJson(fs, metaInfo, child(archiveDir, PENDING_META_INFO_FILE_NAME), true)
    }

    /**
     * 保存单个 MetaDataItem 到指定目录
     * @return 生成的文件名
     */
    fun saveDataItem(
        fs: IFileSystem,
        dataItem: MetaDataItem,
        archiveDir: String,
        prettyFormat: Boolean = true
    ): String {
        // 使用 name 字段作为文件名，确保唯一性
        val fileName = "${dataItem.name}${DATA_ITEM_FILE_EXTENSION}"
        val path = child(archiveDir, fileName)
        if (!archiveChildStaysInside(archiveDir, dataItem.name, DATA_ITEM_FILE_EXTENSION)) {
            throw IOException(path)
        }
        val parent = Paths.get(path).parent?.toString()
        if (parent != null && fs.fileType(parent) == IFileType.TYPE_NONE && !fs.mkdirs(parent)) {
            throw IOException(parent)
        }
        writeJson(fs, dataItem, path, prettyFormat)
        return fileName
    }

    /** @return null when the descriptor does not exist */
    fun readDataItemSafe(fs: IFileSystem, fileName: String, archiveDir: String): MetaDataItem? {
        val path = child(archiveDir, fileName)
        if (fs.fileType(path) == IFileType.TYPE_NONE) return null
        return JSON.parseObject(readText(fs, path), MetaDataItem::class.java)
    }

    fun readDataItem(fs: IFileSystem, fileName: String, archiveDir: String): MetaDataItem {
        val path = child(archiveDir, fileName)
        return JSON.parseObject(readText(fs, path), MetaDataItem::class.java)
            ?: throw IOException(path)
    }

    fun readDataItems(fs: IFileSystem, fileNames: List<String>, archiveDir: String): List<MetaDataItem> =
        fileNames.mapNotNull { readDataItemSafe(fs, it, archiveDir) }

    /**
     * Reads through the app process's own file permissions. Only for callers that cannot
     * pass an [IFileSystem] yet; a group directory the app process cannot read yields
     * no items here.
     */
    fun readDataItems(fileNames: List<String>, archivePath: String): List<MetaDataItem> =
        fileNames.mapNotNull { name ->
            val file = File(archivePath, name)
            if (!file.exists()) null else JSON.parseObject(file.readText(), MetaDataItem::class.java)
        }

    /** Like the [readDataItems] overload without a file system: app-process permissions only. */
    fun readDataItem(fileName: String, archivePath: String): MetaDataItem =
        JSON.parseObject(File(archivePath, fileName).readText(), MetaDataItem::class.java)

    fun read(fs: IFileSystem, jsonFile: String): MetaInfo? {
        return try {
            JSON.parseObject(readText(fs, jsonFile), MetaInfo::class.java)
        } catch (e: Exception) {
            android.util.Log.e("MetaInfoHelper", "Failed to parse meta info: $jsonFile", e)
            null
        }
    }

    /**
     * 读取 permissions.json 文件
     * @return 文件不存在时返回 null；存在但读取或解析失败时抛出，不当成空列表
     */
    fun readPermissions(fs: IFileSystem, permissionsFile: String): List<MetaPermission>? {
        if (fs.fileType(permissionsFile) == IFileType.TYPE_NONE) return null
        return JSON.parseArray(readText(fs, permissionsFile), MetaPermission::class.java)
            ?: throw IOException(permissionsFile)
    }

    /** 写入 permissions.json 文件，失败时抛出 */
    fun writePermissions(
        fs: IFileSystem,
        permissions: List<MetaPermission>,
        archiveDir: String,
        prettyFormat: Boolean = true
    ) {
        writeJson(fs, permissions, child(archiveDir, PERMISSIONS_FILE_NAME), prettyFormat)
    }

    /**
     * 将 MetaInfo 写入存档目录
     * 注意：permissions 字段不会被序列化到 meta-info.json 中，需要单独调用 writePermissions 方法保存
     * @return 是否写入成功
     */
    fun writeToArchive(
        fs: IFileSystem,
        metaInfo: MetaInfo,
        archiveDir: String,
        prettyFormat: Boolean = true
    ): Boolean = try {
        writeJson(fs, metaInfo, child(archiveDir, META_INFO_FILE_NAME), prettyFormat)
        true
    } catch (e: Exception) {
        e.printStackTrace()
        false
    }

    /**
     * Stored bytes of [archives]: their data items, extra items and shared APKs. Snapshots
     * of one version share an APK payload, so each `{versionCode}/{stem}` counts once.
     */
    fun storedSize(archives: Collection<ArchiveItem>, sharedApkOf: (ArchiveItem) -> MetaDataItem?): Long {
        val apks = HashMap<String, Long>()
        var total = 0L
        for (archive in archives) {
            total += archive.dataItems.sumOf { it.targetSize } + archive.extraItems.keys.sumOf { it.targetSize }
            val pkg = archive.metaInfo.packageInfo ?: continue
            val key = "${pkg.packageName}/${pkg.versionCode}/${SharedApks.stem(pkg)}"
            if (key !in apks) sharedApkOf(archive)?.let { apks[key] = it.targetSize }
        }
        return total + apks.values.sum()
    }

    private fun child(dir: String, name: String): String = Paths.get(dir, name).toString()

    private fun writeJson(fs: IFileSystem, obj: Any, path: String, prettyFormat: Boolean) {
        writeText(fs, path, JsonUtils.toJsonString(obj, prettyFormat))
    }
}

private fun readTextThroughFs(fs: IFileSystem, path: String): String {
    val pfd = fs.openInputStream(path) ?: throw IOException(path)
    return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
}

private fun writeTextThroughFs(fs: IFileSystem, path: String, text: String) {
    val pfd = fs.openOutputStream(path) ?: throw IOException(path)
    ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { it.write(text.toByteArray()) }
}
