package tiiehenry.android.app.snapshot.archive

import java.nio.file.Paths
import java.util.UUID

/**
 * What lives directly in a package directory `{groupRoot}/{packageName}/`:
 *
 * - committed snapshots: any other non-dot directory with `meta-info.json`;
 * - [APKS_DIR]`/{versionCode}/{stem}.*`: APKs shared by every snapshot, see [SharedApks];
 * - [INSTANCES_DIR]`/{id}/`: fixed instances, see `InstancePaths`;
 * - [PENDING_PREFIX]`{uuid}`[PENDING_SUFFIX]: a snapshot being made, renamed on commit;
 *   a new shared APK is packed in its [APK_STAGING_DIR] first.
 *
 * Names starting with `.` are never snapshots. Instance slots being replaced use
 * [COMMITTING_SUFFIX] inside [INSTANCES_DIR].
 */
object PackageDirLayout {
    const val APKS_DIR = "apks"
    const val INSTANCES_DIR = "instances"
    const val PENDING_PREFIX = ".snapshot-"
    const val PENDING_SUFFIX = ".pending"
    const val APK_STAGING_DIR = ".apk-staging"
    const val COMMITTING_SUFFIX = ".committing"

    fun isReserved(name: String): Boolean = name == APKS_DIR || name == INSTANCES_DIR

    /** Directory names that may hold a snapshot; the manifest still decides. */
    fun mayBeSnapshot(name: String): Boolean = !isReserved(name) && !name.startsWith(".")

    fun isPendingSnapshot(name: String): Boolean =
        name.length > PENDING_PREFIX.length + PENDING_SUFFIX.length &&
            name.startsWith(PENDING_PREFIX) && name.endsWith(PENDING_SUFFIX)

    fun newPendingName(id: UUID = UUID.randomUUID()): String = "$PENDING_PREFIX$id$PENDING_SUFFIX"

    fun child(packageDir: String, name: String): String = Paths.get(packageDir, name).toString()

    fun apksDir(packageDir: String): String = child(packageDir, APKS_DIR)

    fun apkVersionDir(packageDir: String, versionCode: Long): String = "$packageDir/$APKS_DIR/$versionCode"

    fun instancesDir(packageDir: String): String = child(packageDir, INSTANCES_DIR)

    fun apkStagingDir(pendingDir: String): String = child(pendingDir, APK_STAGING_DIR)
}
