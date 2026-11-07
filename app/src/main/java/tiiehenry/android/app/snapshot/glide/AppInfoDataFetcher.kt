package tiiehenry.android.app.snapshot.glide

import android.graphics.Bitmap
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.data.DataFetcher
import tiiehenry.android.app.snapshot.app.AppInfo
import java.io.FileNotFoundException

class AppInfoDataFetcher(private val appInfo: AppInfo) : DataFetcher<Bitmap> {
    
    override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in Bitmap>) {
        try {
            // 默认图标走请求的 error 占位，不进缓存；否则之后补进图标或装上应用仍显示默认图标
            val icon = appInfo.loadIconOrNull()
            if (icon != null) {
                callback.onDataReady(icon)
            } else {
                callback.onLoadFailed(FileNotFoundException("No icon for ${appInfo.packageName}"))
            }
        } catch (e: Exception) {
            callback.onLoadFailed(e)
        }
    }
    
    override fun cleanup() {
        // Bitmap 的清理由 AppInfo 自己管理，这里不需要额外处理
    }
    
    override fun cancel() {
        // 由于是同步加载，不需要取消操作
    }
    
    override fun getDataClass(): Class<Bitmap> = Bitmap::class.java
    
    override fun getDataSource(): DataSource = DataSource.LOCAL
}
