package tiiehenry.android.app.snapshot.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem

class AppInfoModelLoaderTest {

    @Test
    fun `cache key separates user version and group icon path`() {
        val base = AppInfoModelLoader.cacheKey(app())
        assertNotEquals(base, AppInfoModelLoader.cacheKey(app(userId = 10)))
        assertNotEquals(base, AppInfoModelLoader.cacheKey(app(versionCode = 2)))
        assertNotEquals(base, AppInfoModelLoader.cacheKey(app(iconFile = "/snap/b/com.example.png")))
        assertEquals(base, AppInfoModelLoader.cacheKey(app()))
    }

    private fun app(
        userId: Int = 0,
        versionCode: Long = 1,
        iconFile: String = "/snap/a/com.example.png",
    ): AppInfo =
        AppInfo(
            BatchTestStubFileSystem,
            BatchTestStubAppManager,
            "com.example",
            userId,
            versionCode = versionCode,
        ).apply { archiveIconFile = iconFile }
}
