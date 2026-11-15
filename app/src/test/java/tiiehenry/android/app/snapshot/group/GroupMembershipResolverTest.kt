package tiiehenry.android.app.snapshot.group
// 验收：AS-09.5、AS-19.3。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupMembershipResolverTest {

    private fun groupWith(id: String, vararg pkgs: String): SnapGroup {
        val group = SnapGroup(id)
        group.replaceApps(pkgs.map { pkg -> ArchivedApp(group, "/data/$pkg", "/icons/$pkg.png") })
        return group
    }

    @Test
    fun joinTargets_dropsWrongUserAndAlreadyMember() {
        val indie = groupWith("indie")
        val otherUser = groupWith("other")
        val already = groupWith("already", "com.foo")
        val cards = listOf(
            JoinTargetCard(indie, setId = null, userId = 0),
            JoinTargetCard(otherUser, setId = null, userId = 10),
            JoinTargetCard(already, setId = null, userId = 0),
        )
        val result = GroupMembershipResolver.joinTargets(cards, "com.foo", 0)
        assertEquals(listOf(indie), result.map { it.group })
    }

    @Test
    fun joinTargets_includesSetGroupsInArchiveOrder() {
        val indie = groupWith("indie")
        val inSet = groupWith("inset")
        val cards = listOf(
            JoinTargetCard(inSet, setId = "set1", userId = 0),
            JoinTargetCard(indie, setId = null, userId = 0),
        )
        val result = GroupMembershipResolver.joinTargets(cards, "com.foo", 0) { setId ->
            if (setId == "set1") "工作" else null
        }
        assertEquals(listOf(inSet, indie), result.map { it.group })
        assertEquals("set1", result[0].setId)
        assertEquals("工作", result[0].setName)
        assertEquals(null, result[1].setId)
        assertEquals(null, result[1].setName)
    }

    @Test
    fun joinDisplayName_prefixesSetNameOnlyForSetGroups() {
        assertEquals("工作 / inset", GroupMembershipResolver.joinDisplayName("inset", "工作"))
        assertEquals("indie", GroupMembershipResolver.joinDisplayName("indie", null))
        assertEquals("indie", GroupMembershipResolver.joinDisplayName("indie", ""))
    }

    @Test
    fun joinTargets_preservesArchiveOrder() {
        val a = groupWith("a")
        val b = groupWith("b")
        val cards = listOf(
            JoinTargetCard(a, null, 0),
            JoinTargetCard(b, null, 0),
        )
        val result = GroupMembershipResolver.joinTargets(cards, "com.x", 0)
        assertEquals(listOf(a, b), result.map { it.group })
    }

    @Test
    fun membershipRows_exclusiveThenShared() {
        val ex = groupWith("ex")
        val sh = groupWith("sh")
        val rows = GroupMembershipResolver.membershipRows(
            AppGroupMembership("com.foo", 0, listOf(ex), listOf(sh))
        )
        assertEquals(2, rows.size)
        assertTrue(rows[0].exclusive && rows[0].group === ex)
        assertTrue(!rows[1].exclusive && rows[1].group === sh)
    }

    /** 验收：AS-09。同用户独占分组还没扫成功时，查询是未知，不当成没有 owner。 */
    @Test
    fun queryExclusiveOwners_failedScanIsUnknownEvenWhenMemoryHasThePackage() {
        val failed = scannedGroup("failed", "com.foo", scanned = false)
        val lookup = GroupMembershipResolver.queryExclusiveOwners(listOf(failed), "com.foo", 0)
        assertTrue(lookup is ExclusiveOwnerLookup.Unknown)
    }

    /** 验收：AS-09。扫描成功的空独占组是已知的空名单。 */
    @Test
    fun queryExclusiveOwners_successfulEmptyGroupIsKnownEmpty() {
        val empty = scannedGroup("empty", scanned = true)
        val lookup = GroupMembershipResolver.queryExclusiveOwners(listOf(empty), "com.foo", 0)
        val known = lookup as ExclusiveOwnerLookup.Known
        assertTrue(known.owners.isEmpty())
    }

    /** 验收：AS-09。别的用户没扫成功，不影响当前用户。 */
    @Test
    fun queryExclusiveOwners_otherUserFailureDoesNotHideThisUser() {
        val otherUser = scannedGroup("other", "com.foo", userId = 10, scanned = false)
        val mine = scannedGroup("mine", "com.foo", scanned = true)
        val lookup = GroupMembershipResolver.queryExclusiveOwners(
            listOf(otherUser, mine), "com.foo", 0
        )
        val known = lookup as ExclusiveOwnerLookup.Known
        assertEquals(listOf(mine), known.owners)
    }

    /** 验收：AS-19。另一独占组已有同包时返回该包；共享、跨用户和自身都不算。 */
    @Test
    fun exclusiveConflicts_onlyAnotherExclusiveOwnerOnTheSameUser() {
        val self = scannedGroup("self", "com.foo", "com.bar", scanned = true)
        val other = scannedGroup("other", "com.foo", scanned = true)
        val shared = SnapGroup("shared").detach(exclusive = false)
        shared.replaceApps(listOf(ArchivedApp(shared, "/data/com.bar", "/icons/com.bar.png")))
        val otherUser = scannedGroup("user10", "com.bar", userId = 10, scanned = true)
        val groups = listOf(self, other, shared, otherUser)
        assertEquals(
            listOf("com.foo"),
            GroupMembershipResolver.exclusiveConflicts(groups, "self", listOf("com.foo", "com.bar"), 0),
        )
        assertTrue(
            GroupMembershipResolver.exclusiveConflicts(
                listOf(self, shared), "self", listOf("com.bar"), 0
            ).isEmpty()
        )
        assertTrue(
            GroupMembershipResolver.exclusiveConflicts(listOf(self), "self", listOf("com.foo"), 0).isEmpty()
        )
    }

    private fun scannedGroup(
        id: String,
        vararg pkgs: String,
        userId: Int = 0,
        scanned: Boolean = true,
    ): SnapGroup {
        val group = SnapGroup(id).detach(userId = userId, exclusive = true)
        group.appsScanSucceeded = scanned
        if (pkgs.isNotEmpty()) {
            group.replaceApps(pkgs.map { pkg -> ArchivedApp(group, "/data/$pkg", "/icons/$pkg.png") })
        }
        return group
    }
}
