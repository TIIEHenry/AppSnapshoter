package tiiehenry.android.app.snapshot.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo

/** 验收：AS-28.3（摘要缓存与取消点）、AS-28.4（批量删除只扫一次清单）；r10-5。 */
class SharedApkDigestTest {
    private class MapCache : ApkDigestCache {
        val map = mutableMapOf<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, md5: String) {
            map[key] = md5
        }
    }

    private val paths = listOf("/data/app/a/base.apk", "/data/app/a/split.apk")
    private val sizes = mutableMapOf("/data/app/a/base.apk" to 10L, "/data/app/a/split.apk" to 20L)
    private val hashed = mutableListOf<String>()
    private fun key(path: String) = SharedApks.apkFileKey(path, sizes.getValue(path), 1000L)
    private fun md5(path: String): String {
        hashed += path
        return "md5-${path.substringAfterLast('/')}"
    }

    @Test fun `unchanged APKs are hashed once`() {
        val cache = MapCache()
        val first = SharedApks.installedDigest(paths, ::key, ::md5, cache)
        val second = SharedApks.installedDigest(paths, ::key, ::md5, cache)
        assertEquals(first, second)
        assertEquals(SharedApks.contentDigest(listOf("md5-base.apk", "md5-split.apk")), first)
        assertEquals(paths, hashed)
    }

    @Test fun `a changed size or path is hashed again`() {
        val cache = MapCache()
        SharedApks.installedDigest(paths, ::key, ::md5, cache)
        sizes["/data/app/a/split.apk"] = 21L
        SharedApks.installedDigest(paths, ::key, ::md5, cache)
        assertEquals(paths + "/data/app/a/split.apk", hashed)
    }

    @Test fun `unreadable length or mtime is hashed and not cached`() {
        assertNull(SharedApks.apkFileKey("/x.apk", 0L, 1000L))
        assertNull(SharedApks.apkFileKey("/x.apk", 10L, 0L))
        val cache = MapCache()
        SharedApks.installedDigest(paths, { null }, ::md5, cache)
        assertEquals(emptyMap<String, String>(), cache.map)
        assertEquals(paths, hashed)
    }

    @Test fun `a failed hash yields no digest and is not cached`() {
        val cache = MapCache()
        val digest = SharedApks.installedDigest(paths, ::key, { if (it.endsWith("split.apk")) error("io") else md5(it) }, cache)
        assertNull(digest)
        assertEquals(setOf(key(paths[0])), cache.map.keys)
    }

    @Test fun `cancellation stops before the next file that must be hashed`() {
        val cache = MapCache()
        var checks = 0
        assertThrows(IllegalStateException::class.java) {
            SharedApks.installedDigest(paths, ::key, ::md5, cache) {
                if (++checks == 2) throw IllegalStateException("cancelled")
            }
        }
        assertEquals(listOf(paths[0]), hashed)
        hashed.clear()
        checks = 0
        SharedApks.installedDigest(paths, ::key, ::md5, cache) { checks++ }
        assertEquals(1, checks)
        assertEquals(listOf(paths[1]), hashed)
    }

    private fun manifest(versionCode: Long, size: Long, digest: String?) = SnapshotManifest.Read(
        MetaInfo().apply {
            packageInfo = MetaPackageInfo("A", "com.a", versionCode, "1", 0L, 0, 0L, size).apply { apkDigest = digest }
        }
    )

    @Test fun `batch check reads each manifest once and keeps only referenced keys`() {
        val reads = mutableListOf<String>()
        val manifests = mapOf("s1" to manifest(7, 42, "aa"), "s2" to manifest(8, 50, "bb"))
        val keys = listOf(SharedApkKey(7, "42-aa", 42), SharedApkKey(8, "50-cc", 50), SharedApkKey(9, "60-dd", 60))
        val referenced = sharedApksReferencedOnDisk(
            entries = { listOf(PackageDirLayout.APKS_DIR, "s1", "s2") },
            manifestOf = { reads += it; manifests.getValue(it) },
            keys = keys,
        )
        assertEquals(setOf(keys[0]), referenced)
        assertEquals(listOf("s1", "s2"), reads)
    }

    @Test fun `batch check keeps every key when the listing fails or a manifest is unreadable`() {
        val keys = listOf(SharedApkKey(7, "42-aa", 42), SharedApkKey(8, "50-cc", 50))
        assertEquals(keys.toSet(), sharedApksReferencedOnDisk({ null }, { SnapshotManifest.NotSnapshot }, keys))
        assertEquals(
            keys.toSet(),
            sharedApksReferencedOnDisk({ listOf("s1") }, { SnapshotManifest.Unreadable }, keys),
        )
    }

    @Test fun `batch check stops reading once every key is referenced`() {
        val reads = mutableListOf<String>()
        val key = SharedApkKey(7, "42-aa", 42)
        sharedApksReferencedOnDisk(
            entries = { listOf("s1", "s2") },
            manifestOf = { reads += it; manifest(7, 42, "aa") },
            keys = listOf(key),
        )
        assertEquals(listOf("s1"), reads)
    }
}
