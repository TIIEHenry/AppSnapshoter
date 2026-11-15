package tiiehenry.android.app.snapshot.archive

import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import java.nio.file.Paths
import java.security.MessageDigest

/**
 * APKs shared by every snapshot of a package live at `apks/{versionCode}/{stem}.json`
 * plus one payload with the same stem.
 *
 * Manifests that record [MetaPackageInfo.getApkDigest] use `{size}-{digest}`. Manifests
 * without it resolve to the bare `{size}`; new snapshots never write, reuse or delete that
 * name because its content was never identified. A restore that has to install the APK of a
 * digest manifest whose `{size}-{digest}` is missing may still read `{size}` of the same
 * version, and installs it only when the extracted files match the digest (AS-02.4).
 */
object SharedApks {
    const val DIR_NAME = PackageDirLayout.APKS_DIR

    fun dir(packageDir: String, versionCode: Long): String = PackageDirLayout.apkVersionDir(packageDir, versionCode)

    fun stem(size: Long, apkDigest: String?): String =
        if (apkDigest.isNullOrBlank()) size.toString() else "$size-${apkDigest.lowercase()}"

    fun stem(packageInfo: MetaPackageInfo): String = stem(packageInfo.size, packageInfo.apkDigest)

    fun descriptorName(packageInfo: MetaPackageInfo): String =
        "${stem(packageInfo)}${MetaInfoHelper.DATA_ITEM_FILE_EXTENSION}"

    /** True for the descriptor and payload of [stem]; other stems of the same size do not match. */
    fun belongsTo(fileName: String, stem: String): Boolean = fileName.substringBefore(".") == stem

    /** The `{size}` descriptor of the same version, written before APKs were keyed by content. */
    fun legacyDescriptorName(packageInfo: MetaPackageInfo): String =
        "${packageInfo.size}${MetaInfoHelper.DATA_ITEM_FILE_EXTENSION}"

    /**
     * The digest that APKs extracted from [payloadFile] must match before they are installed:
     * the manifest's digest when the payload is not its own `{size}-{digest}`, so its content
     * was never checked against this snapshot; null when no check is needed or possible.
     */
    fun digestToVerifyBeforeInstall(packageInfo: MetaPackageInfo, payloadFile: String): String? {
        val digest = packageInfo.apkDigest?.takeIf { it.isNotBlank() } ?: return null
        return if (belongsTo(payloadFile, stem(packageInfo))) null else digest.lowercase()
    }

    /**
     * Extracted APK paths in the order [contentDigest] saw the installed files: the base APK,
     * then splits by split name (`split_{name}.apk`), as `ApplicationInfo.splitSourceDirs` lists them.
     */
    val installedDigestOrder: Comparator<String> = compareBy<String>(
        { Paths.get(it).fileName.toString() != "base.apk" },
        { Paths.get(it).fileName.toString().removePrefix("split_").removeSuffix(".apk") },
        { it },
    )

    /** [contentDigest] of extracted APKs in [installedDigestOrder]; null when any file cannot be hashed. */
    fun extractedDigest(paths: List<String>, md5: (String) -> String?): String? =
        contentDigest(paths.sortedWith(installedDigestOrder).map { path ->
            try { md5(path) } catch (_: Exception) { null }
        })

    /**
     * Identity of the installed APK set, in install order (base first, then splits).
     * Null when any file could not be hashed, so no stored payload can be proven equal.
     */
    fun contentDigest(fileMd5s: List<String?>): String? {
        if (fileMd5s.isEmpty() || fileMd5s.any { it.isNullOrBlank() }) return null
        val digest = MessageDigest.getInstance("MD5")
        digest.update(fileMd5s.joinToString("\n") { it!!.lowercase() }.toByteArray())
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * [contentDigest] of the installed APKs, reading each file's md5 from [cache] when its path,
     * length and mtime are unchanged. [fileKey] returns null when length or mtime cannot be read;
     * that file is then hashed and not cached. [checkCancelled] runs before every file that has
     * to be hashed and throws to stop.
     */
    fun installedDigest(
        paths: List<String>,
        fileKey: (String) -> String?,
        md5: (String) -> String?,
        cache: ApkDigestCache,
        checkCancelled: () -> Unit = {},
    ): String? = contentDigest(paths.map { path ->
        val key = try { fileKey(path) } catch (_: Exception) { null }
        key?.let(cache::get)?.takeIf { it.isNotBlank() } ?: run {
            checkCancelled()
            val value = try { md5(path) } catch (_: Exception) { null }
            if (key != null && !value.isNullOrBlank()) cache.put(key, value)
            value
        }
    })

    fun apkFileKey(path: String, length: Long, lastModified: Long): String? =
        if (length <= 0 || lastModified <= 0) null else "$path|$length|$lastModified"

    /** A stored payload is reused only when its descriptor still describes it byte for byte. */
    fun payloadReusable(
        descriptor: MetaDataItem?,
        payloadIsFile: Boolean,
        payloadLength: () -> Long,
        payloadMd5: () -> String?,
    ): Boolean {
        if (descriptor == null || !payloadIsFile || descriptor.md5.isNullOrBlank()) return false
        return payloadLength() == descriptor.targetSize &&
            payloadMd5().equals(descriptor.md5, ignoreCase = true)
    }

    /**
     * Payload file name to reuse, or null when a new one must be packed.
     * [descriptor.file] must stay inside [apkDir] the way `RestorePreflight.childPath`
     * requires, be a direct child, and [belongsTo] [stem]. The extension a new pack
     * would use is not consulted.
     */
    fun reusablePayloadName(
        descriptor: MetaDataItem?,
        apkDir: String,
        stem: String,
        payloadIsFile: (fileName: String) -> Boolean,
        payloadLength: (fileName: String) -> Long,
        payloadMd5: (fileName: String) -> String?,
    ): String? {
        val name = descriptor?.file?.let { directPayloadName(apkDir, it, stem) } ?: return null
        if (!payloadReusable(descriptor, payloadIsFile(name), { payloadLength(name) }, { payloadMd5(name) })) {
            return null
        }
        return name
    }

    /**
     * Direct child of [apkDir] that [belongsTo] [stem], or null when [child] is blank,
     * absolute, contains a `.` or `..` segment, or leaves the directory.
     */
    fun directPayloadName(apkDir: String, child: String, stem: String): String? {
        if (child.isBlank()) return null
        val path = Paths.get(child)
        if (path.isAbsolute || path.any { it.toString() == "." || it.toString() == ".." }) return null
        val root = Paths.get(apkDir).toAbsolutePath().normalize()
        val resolved = root.resolve(path).normalize()
        if (resolved.parent != root || !resolved.startsWith(root)) return null
        val name = resolved.fileName.toString()
        if (!belongsTo(child, stem) || !belongsTo(name, stem)) return null
        return name
    }

    /** File the new descriptor keeps; falls back to the payload just published. */
    fun keptPayloadName(apkDir: String, descriptorFile: String?, stem: String, publishedPayload: String): String =
        descriptorFile?.let { directPayloadName(apkDir, it, stem) } ?: publishedPayload

    /** Same-stem names that are neither the descriptor nor the payload it points at. */
    fun unpointedStemFiles(names: List<String>, stem: String, descriptorName: String, keepPayload: String): List<String> =
        names.filter { name -> name != descriptorName && name != keepPayload && belongsTo(name, stem) }
}

internal sealed interface SnapshotManifest {
    data object NotSnapshot : SnapshotManifest
    data object Unreadable : SnapshotManifest
    data class Read(val meta: MetaInfo) : SnapshotManifest
}

/**
 * Whether a snapshot directory still on disk may need `apks/{versionCode}/{stem}`.
 * Reads the disk rather than the loaded archive table, which misses unparsable and
 * newly synced snapshots. A listing failure, or a directory whose manifest is missing or
 * unreadable, counts as a reference, as in `InstanceCatalog.referencesApk`.
 *
 * [entries] must tell a failed listing (null or throwing) from an empty directory, as
 * `IFileSystem.listDirOrNull` does; `IFileSystem.listDir` reports both as empty.
 * A manifest without a digest may have been rewritten by an older version that drops
 * unknown fields, so it references both `{size}` and every `{size}-*` of its version.
 */
internal fun sharedApkReferencedOnDisk(
    entries: () -> List<String>?,
    manifestOf: (String) -> SnapshotManifest,
    versionCode: Long,
    stem: String,
): Boolean {
    val key = SharedApkKey(versionCode, stem, 0L)
    return key in sharedApksReferencedOnDisk(entries, manifestOf, listOf(key))
}

/** One shared APK: `apks/{versionCode}/{stem}`; [size] is what instances reference it by. */
data class SharedApkKey(val versionCode: Long, val stem: String, val size: Long)

/**
 * [sharedApkReferencedOnDisk] for several APKs with one listing and at most one read per
 * manifest. Returns the keys that stay referenced; all of them when the listing fails or an
 * entry is unreadable.
 */
internal fun sharedApksReferencedOnDisk(
    entries: () -> List<String>?,
    manifestOf: (String) -> SnapshotManifest,
    keys: Collection<SharedApkKey>,
): Set<SharedApkKey> {
    val all = keys.toSet()
    val names = try {
        entries()
    } catch (_: Exception) {
        return all
    } ?: return all
    val referenced = mutableSetOf<SharedApkKey>()
    for (name in names) {
        if (referenced.size == all.size) break
        if (PackageDirLayout.isReserved(name)) continue
        val manifest = try {
            manifestOf(name)
        } catch (_: Exception) {
            SnapshotManifest.Unreadable
        }
        when (manifest) {
            SnapshotManifest.NotSnapshot -> Unit
            SnapshotManifest.Unreadable -> return all
            is SnapshotManifest.Read -> {
                val pkg = manifest.meta.packageInfo ?: return all
                all.filterTo(referenced) { key ->
                    pkg.versionCode == key.versionCode && (SharedApks.stem(pkg) == key.stem ||
                        (pkg.apkDigest.isNullOrBlank() && key.stem.startsWith("${pkg.size}-")))
                }
            }
        }
    }
    return referenced
}

/** Installed-APK md5 by [SharedApks.apkFileKey]. */
interface ApkDigestCache {
    fun get(key: String): String?
    fun put(key: String, md5: String)
}

/**
 * A directory without a committed or pending manifest is treated as unreadable, not absent.
 * So is [IFileType.TYPE_NONE]: the entry was just listed, and a failed remote `exists()`
 * also reports it.
 */
internal fun readSnapshotManifest(fs: IFileSystem, entryPath: String): SnapshotManifest {
    when (fs.fileType(entryPath)) {
        IFileType.TYPE_DIR -> Unit
        IFileType.TYPE_FILE -> return SnapshotManifest.NotSnapshot
        else -> return SnapshotManifest.Unreadable
    }
    for (name in listOf(MetaInfoHelper.META_INFO_FILE_NAME, MetaInfoHelper.PENDING_META_INFO_FILE_NAME)) {
        val manifest = Paths.get(entryPath, name).toString()
        if (fs.fileType(manifest) == IFileType.TYPE_FILE) {
            return MetaInfoHelper.read(fs, manifest)?.let { SnapshotManifest.Read(it) }
                ?: SnapshotManifest.Unreadable
        }
    }
    return SnapshotManifest.Unreadable
}
