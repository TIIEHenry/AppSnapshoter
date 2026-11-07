package tiiehenry.android.snapshot.app;

import android.os.UserHandle;

import java.util.List;

/**
 * 权限管理接口 - 负责权限管理、AppOps、SSAID
 */
public interface IPermissionManager {

    // ========== 权限查询与设置 ==========
    /** Throws when the permissions cannot be read; an empty list means the package has none. */
    List<AppPermission> getPermissions(String packageName, int userId);

    boolean setAppPermission(String packageName, int userId, AppPermission permission);

    boolean setAppPermissions(String packageName, int userId, List<AppPermission> permissions);

    void grantRuntimePermission(String packageName, String permName, UserHandle user);

    void revokeRuntimePermission(String packageName, String permName, UserHandle user);

    int getPermissionFlags(String packageName, String permName, UserHandle user);

    void updatePermissionFlags(String packageName, String permName, UserHandle user, int flagMask, int flagValues);

    // ========== AppOps 管理 ==========
    /** -1 when the package has no uid; throws when the uid cannot be read. */
    int getPackageUid(String packageName, int userId);

    UserHandle getUserHandle(int userId);

    boolean setOpsMode(int code, int uid, String packageName, int mode);

    boolean resetAppOps(int userId, String packageName);

    // ========== SSAID 管理 ==========
    /** Null means the package has no SSAID; a read failure throws instead. */
    String getPackageSsaidAsUser(String packageName, int uid, int userId);

    /** False when the uid cannot be resolved or the write was not applied. */
    boolean setPackageSsaidAsUser(String packageName, int userId, String ssaid);
}
