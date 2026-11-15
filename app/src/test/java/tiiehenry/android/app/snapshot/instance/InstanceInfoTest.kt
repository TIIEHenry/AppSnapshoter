package tiiehenry.android.app.snapshot.instance
// 验收：AS-55.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstanceInfoTest {

    private fun instance(id: String, name: String, account: String) = AppInstance(
        id = id,
        name = name,
        account = account,
        note = "",
        createdAt = 1L,
        updatedAt = 2L,
    )

    @Test
    fun check_requiresNameAndKeepsAccount() {
        val ok = InstanceNames.check("  工作  ", " a@b ", "", emptyList(), null)
        val info = (ok as InstanceInfoCheck.Ok).info
        assertEquals("工作", info.name)
        assertEquals("a@b", info.account)
        assertTrue(InstanceNames.check(" ", "", "", emptyList(), null) is InstanceInfoCheck.NameInvalid)
        assertTrue(InstanceNames.check("a/b", "", "", emptyList(), null) is InstanceInfoCheck.NameInvalid)
    }

    @Test
    fun check_rejectsDuplicateNameAndAccount() {
        val existing = listOf(instance("id1", "工作", "alice"))
        assertTrue(
            InstanceNames.check("工作", "bob", "", existing, null) is InstanceInfoCheck.NameTaken
        )
        assertTrue(
            InstanceNames.check("生活", "alice", "", existing, null) is InstanceInfoCheck.AccountTaken
        )
        val same = InstanceNames.check("工作", "alice", "备注", existing, "id1")
        assertTrue(same is InstanceInfoCheck.Ok)
        val bound = listOf(instance("id1", "工作", "alice").copy(externalId = "acct-1"))
        assertTrue(
            InstanceNames.check("生活", "bob", "", bound, null, "acct-1") is InstanceInfoCheck.ExternalTaken
        )
    }

    @Test
    fun external_id_allows_slash_and_rejects_controls() {
        val ok = InstanceNames.check("生活", "", "", emptyList(), null, "xai/acct-1")
        assertEquals("xai/acct-1", (ok as InstanceInfoCheck.Ok).info.externalId)
        val padded = InstanceNames.check("生活", "", "", emptyList(), null, " xai/acct-1 ")
        assertEquals("xai/acct-1", (padded as InstanceInfoCheck.Ok).info.externalId)
        val slashed = InstanceNames.check("其他", "", "", emptyList(), null, "a\\b")
        assertEquals("a\\b", (slashed as InstanceInfoCheck.Ok).info.externalId)
        assertTrue(InstanceNames.check("生活", "", "", emptyList(), null, "xai\nacct") is InstanceInfoCheck.ExternalInvalid)
        assertTrue(InstanceNames.check("生活", "", "", emptyList(), null, "a\u0000b") is InstanceInfoCheck.ExternalInvalid)
        assertTrue(InstanceNames.check("生活", "", "", emptyList(), null, "a".repeat(81)) is InstanceInfoCheck.ExternalInvalid)
        assertTrue(InstanceNames.check("a/b", "", "", emptyList(), null) is InstanceInfoCheck.NameInvalid)
        val taken = listOf(instance("id1", "工作", "alice").copy(externalId = "xai/acct-1"))
        assertTrue(
            InstanceNames.check("生活", "", "", taken, null, "xai/acct-1") is InstanceInfoCheck.ExternalTaken
        )
    }

    @Test
    fun slotId_hidesCommitDirs() {
        assertTrue(InstanceNames.isSlotId("abc123"))
        assertFalse(InstanceNames.isSlotId("abc123.committing"))
        assertFalse(InstanceNames.isSlotId("abc123.previous"))
        assertEquals("abc123", InstanceNames.baseId("abc123"))
        assertEquals("abc123", InstanceNames.baseId("abc123.committing"))
        assertEquals("abc123", InstanceNames.baseId("abc123.previous"))
        assertEquals(null, InstanceNames.baseId("abc123.other"))
    }

    @Test
    fun meta_roundTrip_keepsAccount() {
        val original = AppInstance("abc123", "工作", "alice", "公司", 10L, 20L)
        assertEquals(original, InstanceMeta.decode(InstanceMeta.encode(original)))
    }

    @Test
    fun meta_rejects_broken_json_without_throwing() {
        assertEquals(null, InstanceMeta.decode("{not json"))
        assertEquals(null, InstanceMeta.decode(""))
        assertEquals(null, InstanceMeta.decode("[]"))
    }

    @Test
    fun meta_rejects_invalid_slot_id_or_empty_name() {
        assertEquals(null, InstanceMeta.decode("""{"id":"../escape","name":"x"}"""))
        assertEquals(null, InstanceMeta.decode("""{"id":"abc123","name":""}"""))
    }
}
