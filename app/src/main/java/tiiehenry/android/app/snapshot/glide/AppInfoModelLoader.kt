package tiiehenry.android.app.snapshot.glide

import android.graphics.Bitmap
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.signature.ObjectKey
import tiiehenry.android.app.snapshot.app.AppInfo

class AppInfoModelLoader : ModelLoader<AppInfo, Bitmap> {
    
    override fun buildLoadData(
        model: AppInfo,
        width: Int,
        height: Int,
        options: Options
    ): ModelLoader.LoadData<Bitmap> {
        return ModelLoader.LoadData(
            ObjectKey(cacheKey(model)),
            AppInfoDataFetcher(model)
        )
    }

    companion object {
        /** 同名包在不同用户、版本或分组图标路径下是不同的图标，磁盘缓存不能只按包名。 */
        internal fun cacheKey(model: AppInfo): String =
            "${model.packageName}|${model.userId}|${model.versionCode}|${model.archiveIconFile.orEmpty()}"
    }
    
    override fun handles(model: AppInfo): Boolean = true
    
    class Factory : ModelLoaderFactory<AppInfo, Bitmap> {
        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<AppInfo, Bitmap> {
            return AppInfoModelLoader()
        }
        
        override fun teardown() {
            // No cleanup needed
        }
    }
}
