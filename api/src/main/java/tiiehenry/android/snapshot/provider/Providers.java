package tiiehenry.android.snapshot.provider;

import tiiehenry.android.snapshot.app.IAppManager;
import tiiehenry.android.snapshot.file.IFileSystem;

/**
 * 统一的 Provider 管理接口
 * 负责两个 Root 服务的连接，并提供 IAppManager 和 IFileSystem 的访问
 */
public interface Providers {
    /**
     * 发起两个 Root 服务的异步绑定，可在任意线程调用，不阻塞。
     * 已连接或绑定进行中时不重来。
     */
    void bindRootService();

    /**
     * 获取 IAppManager 实例
     * 必须在非主线程调用，会阻塞等待 Service 连接
     *
     * @return IAppManager 实例
     * @throws Exception 如果 Service 未初始化或连接失败
     */
    IAppManager getAppManager() throws Exception;

    /**
     * 获取 IFileSystem 实例
     * 必须在非主线程调用，会阻塞等待 Service 连接
     *
     * @return IFileSystem 实例
     * @throws Exception 如果 Service 未初始化或连接失败
     */
    IFileSystem getFileSystem() throws Exception;

    /**
     * 获取 IPackageManager 实例（包管理）
     * 必须在非主线程调用，会阻塞等待 Service 连接
     *
     * @return IPackageManager 实例
     * @throws Exception 如果 Service 未初始化或连接失败
     */
    tiiehenry.android.snapshot.app.IPackageManager getPackageManager() throws Exception;

    /**
     * 获取 IPermissionManager 实例（权限管理）
     * 必须在非主线程调用，会阻塞等待 Service 连接
     *
     * @return IPermissionManager 实例
     * @throws Exception 如果 Service 未初始化或连接失败
     */
    tiiehenry.android.snapshot.app.IPermissionManager getPermissionManager() throws Exception;

    /**
     * 等待两个 Root 服务都连上，未连接时先发起绑定
     * 必须在非主线程调用，会阻塞等待 Service 连接
     *
     * @return 是否连接成功
     */
    boolean waitForConnection();

    /**
     * 两个 Root 服务的 binder 当前是否都存活，可在任意线程调用，不发起绑定。
     */
    boolean isRootServiceConnected();

    /**
     * 注册连接状态监听：{@link #isRootServiceConnected()} 的值变化时在主线程回调。
     * 重复注册同一个对象只算一次。
     */
    void addRootConnectionListener(RootConnectionListener listener);

    void removeRootConnectionListener(RootConnectionListener listener);

}
