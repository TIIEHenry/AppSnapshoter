package tiiehenry.android.app.snapshot.archive.restore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.snapshot.provider.filesystem.Md5CancelledException

/** 验收：AS-07.5、AS-25.6。 */
class PreflightCancellationTest {
    private fun data(name: String) = MetaDataItem("zstd", name, "$name.tar.zst", 20, 10, "digest", 0, 0, 3)
    private val names = listOf("data", "user", "user_de")
    private val meta = MetaInfo().apply {
        dataItems = names.map { "$it.json" }
        extraItems = emptyMap()
        packageInfo = MetaPackageInfo().apply { versionCode = 7; size = 123 }
    }
    private val descriptors = names.associate { "/group/pkg/snapshot/$it.json" to data(it) }

    private fun prepare(verify: (MetaDataItem, String) -> Boolean, isCancelled: () -> Boolean) =
        RestorePreflight.prepare(
            meta, "/group/pkg/snapshot", "/group/pkg", null, false,
            { name, dir -> descriptors["$dir/$name"] ?: error("missing") },
            verify,
            isCancelled = isCancelled,
        )

    @Test fun `a cancel during one md5 stops before the next one starts`() {
        var cancelled = false
        val verified = mutableListOf<String>()

        assertThrows(PreflightCancelledException::class.java) {
            prepare({ item, _ -> verified += item.name; cancelled = true; true }, { cancelled })
        }
        assertEquals(listOf("data"), verified)
    }

    @Test fun `an md5 stopped part way is a cancel, not a corrupt payload`() {
        val e = assertThrows(PreflightCancelledException::class.java) {
            prepare({ _, _ -> throw Md5CancelledException() }, { false })
        }
        assertTrue(e.cause is Md5CancelledException)
    }

    @Test fun `without a cancel every payload is verified`() {
        val verified = mutableListOf<String>()
        prepare({ item, _ -> verified += item.name; true }, { false })
        assertEquals(names, verified)
    }
}
