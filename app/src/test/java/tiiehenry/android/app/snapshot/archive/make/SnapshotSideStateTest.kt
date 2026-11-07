package tiiehenry.android.app.snapshot.archive.make

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo

/** 验收：AS-03.1。 */
class SnapshotSideStateTest {
    private val errors = mutableListOf<Exception>()

    @Test fun `unresolved uid is a read failure, not an app without SSAID`() {
        var read = false
        val result = readSsaidForSnapshot({ -1 }, { errors += it }) { read = true; "x" }
        assertEquals(SsaidSnapshot("", MetaInfoHelper.SIDE_STATE_READ_FAILED), result)
        assertEquals(false, read)
        assertEquals(1, errors.size)
    }

    @Test fun `thrown uid lookup is an SSAID read failure, not a failed snapshot or uid 0`() {
        var readWith: Int? = null
        val result = readSsaidForSnapshot({ throw IllegalStateException("Failed to get uid") }, { errors += it }) {
            readWith = it
            "x"
        }
        assertEquals(SsaidSnapshot("", MetaInfoHelper.SIDE_STATE_READ_FAILED), result)
        assertNull(readWith)
        assertEquals("Failed to get uid", errors.single().message)
    }

    @Test fun `SSAID is read with the resolved uid`() {
        var readWith: Int? = null
        readSsaidForSnapshot({ 10086 }, { errors += it }) { readWith = it; "abc" }
        assertEquals(10086, readWith)
    }

    @Test fun `thrown SSAID read is recorded as a failure`() {
        val result = readSsaidForSnapshot({ 10086 }, { errors += it }) { error("settings_ssaid.xml") }
        assertEquals(MetaInfoHelper.SIDE_STATE_READ_FAILED, result.state)
        assertEquals("", result.value)
        assertEquals(1, errors.size)
    }

    @Test fun `successful read without a value means the app has no SSAID`() {
        assertEquals(MetaInfoHelper.SIDE_STATE_NONE, readSsaidForSnapshot({ 10086 }, { errors += it }) { null }.state)
        assertEquals(MetaInfoHelper.SIDE_STATE_NONE, readSsaidForSnapshot({ 10086 }, { errors += it }) { "" }.state)
        assertTrue(errors.isEmpty())
    }

    @Test fun `read SSAID is stored`() {
        assertEquals(
            SsaidSnapshot("abc", MetaInfoHelper.SIDE_STATE_SAVED),
            readSsaidForSnapshot({ 10086 }, { errors += it }) { "abc" },
        )
    }

    @Test fun `permission read failure is null while an empty read stays empty`() {
        assertNull(readPermissionsForSnapshot<String>({ errors += it }) { error("root") })
        assertEquals(1, errors.size)
        assertEquals(emptyList<String>(), readPermissionsForSnapshot<String>({ errors += it }) { emptyList() })
    }

    @Test fun `manifest read failures become user-visible backup warnings`() {
        val meta = MetaInfo().apply {
            ssaidState = MetaInfoHelper.SIDE_STATE_READ_FAILED
            permissionsState = MetaInfoHelper.SIDE_STATE_READ_FAILED
        }
        assertEquals(
            listOf(SnapshotWarning.SSAID_READ_FAILED, SnapshotWarning.PERMISSIONS_READ_FAILED),
            snapshotWarnings(meta),
        )
        meta.ssaidState = MetaInfoHelper.SIDE_STATE_NONE
        meta.permissionsState = MetaInfoHelper.SIDE_STATE_SAVED
        assertTrue(snapshotWarnings(meta).isEmpty())
    }

    /** 实例备份的返回文案：有告警时逐行接在成功文案后。 */
    @Test fun `instance backup message carries warning lines only when present`() {
        assertEquals("已更新", withWarningLines("已更新", ""))
        assertEquals("已更新\n未能读取 SSAID\n未能读取权限", withWarningLines("已更新", "未能读取 SSAID\n未能读取权限"))
    }
}
