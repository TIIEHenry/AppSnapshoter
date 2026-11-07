package tiiehenry.android.snapshot.provider;

/**
 * Root 服务连接状态的监听，经 {@link Providers#addRootConnectionListener} 注册。
 * 在主线程回调，不得阻塞；要取服务时切到工作线程。
 */
public interface RootConnectionListener {
    /**
     * @param connected 两个 Root 服务是否都已连上；只在这个值变化时回调
     */
    void onRootConnectionChanged(boolean connected);
}
