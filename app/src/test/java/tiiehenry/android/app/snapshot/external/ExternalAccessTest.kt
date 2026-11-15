package tiiehenry.android.app.snapshot.external
// 验收：AS-20.5、AS-54.1、AS-55.1。

import org.junit.Assert.assertEquals
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.instance.AppInstance

/**
 * 验收：AS-11.1、AS-11.2（`bind_requires_external_id_and_ownership`、`unbind_only_clears_own_binding`）；
 * AS-20.1、AS-20.2、AS-20.3（确认可达、轮询超时、确认后 `RUNNING`）；AS-21.1（`mcp_status_reports_listen_failure`）。
 */
class ExternalAccessTest {
    private val caller = CallerId("com.harnessmanager.android", "abc")

    @Test
    fun disabled_rejects_before_consent() {
        val code = ExternalAccess.decide(ExternalAccessState(), caller, "com.target")
        assertEquals(ExternalAccess.SERVICE_DISABLED, code)
    }

    @Test
    fun enabled_without_approval_needs_consent() {
        val code = ExternalAccess.decide(ExternalAccessState(enabled = true), caller, "com.target")
        assertEquals(ExternalAccess.CONSENT_REQUIRED, code)
    }

    @Test
    fun whitelist_blocks_other_packages() {
        val state = ExternalAccessState(
            enabled = true,
            approved = setOf(caller),
            targetMode = TargetMode.WHITELIST,
            targetPackages = setOf("com.allowed"),
        )
        assertEquals(ExternalAccess.APP_NOT_MANAGED, ExternalAccess.decide(state, caller, "com.other"))
        assertNull(ExternalAccess.decide(state, caller, "com.allowed"))
    }

    @Test
    fun all_mode_allows_any_target_after_consent() {
        val state = ExternalAccessState(
            enabled = true,
            approved = setOf(caller),
            targetMode = TargetMode.ALL,
        )
        assertNull(ExternalAccess.decide(state, caller, "com.any"))
    }

    @Test
    fun store_round_trip() {
        val state = ExternalAccessState(
            enabled = true,
            approved = setOf(caller, ExternalAccess.mcpCaller),
            pending = setOf(CallerId("com.pending", "def")),
            targetMode = TargetMode.ALL,
            targetPackages = setOf("com.allowed"),
            mcpEnabled = true,
            mcpTokenHash = "hash",
        )
        assertEquals(state, ExternalAccessStore.decode(ExternalAccessStore.encode(state)))
    }

    @Test
    fun pending_is_bounded() {
        var state = ExternalAccessState(enabled = true)
        repeat(ExternalAccess.MAX_PENDING + 5) { index ->
            state = ExternalAccess.addPending(state, CallerId("com.pending$index", "cert"))
        }
        assertEquals(ExternalAccess.MAX_PENDING, state.pending.size)
        assertEquals(
            state,
            ExternalAccess.addPending(state, CallerId("com.one-more", "cert")),
        )
    }

    @Test
    fun approved_caller_does_not_need_pending_entry() {
        val state = ExternalAccessState(enabled = true, approved = setOf(caller))
        assertEquals(state, ExternalAccess.addPending(state, caller))
    }

    @Test
    fun approve_moves_only_the_chosen_caller() {
        val a = CallerId("com.a", "aa")
        val b = CallerId("com.b", "bb")
        val state = ExternalAccessState(enabled = true, pending = setOf(a, b))
        val next = ExternalAccess.approve(state, a)
        assertTrue(a in next.approved)
        assertFalse(b in next.approved)
        assertEquals(setOf(b), next.pending)
    }

    @Test
    fun approve_ignores_caller_no_longer_pending() {
        val a = CallerId("com.a", "aa")
        val state = ExternalAccessState(enabled = true, approved = setOf(caller))
        assertEquals(state, ExternalAccess.approve(state, a))
    }

    @Test
    fun reject_removes_only_that_caller() {
        val a = CallerId("com.a", "aa")
        val b = CallerId("com.b", "bb")
        val state = ExternalAccessState(enabled = true, approved = setOf(caller), pending = setOf(a, b))
        val next = ExternalAccess.reject(state, a)
        assertEquals(setOf(b), next.pending)
        assertEquals(setOf(caller), next.approved)
    }

    @Test
    fun revoke_keeps_other_callers_and_mcp() {
        val a = CallerId("com.a", "aa")
        val b = CallerId("com.b", "bb")
        val state = ExternalAccessState(
            enabled = true,
            approved = setOf(a, b, ExternalAccess.mcpCaller),
            mcpEnabled = true,
            mcpTokenHash = "hash",
        )
        val next = ExternalAccess.revoke(state, a)
        assertFalse(a in next.approved)
        assertTrue(b in next.approved)
        assertTrue(ExternalAccess.mcpCaller in next.approved)
        assertEquals(true, next.mcpEnabled)
        assertEquals("hash", next.mcpTokenHash)
    }

    @Test
    fun mcp_identity_requires_mcp_switch() {
        val approved = ExternalAccessState(
            enabled = true,
            approved = setOf(ExternalAccess.mcpCaller),
            mcpEnabled = false,
            targetMode = TargetMode.ALL,
        )
        assertEquals(
            ExternalAccess.SERVICE_DISABLED,
            ExternalAccess.decide(approved, ExternalAccess.mcpCaller, "com.target"),
        )
        assertNull(
            ExternalAccess.decide(
                approved.copy(mcpEnabled = true),
                ExternalAccess.mcpCaller,
                "com.target",
            ),
        )
    }

    @Test
    fun getOperation_passes_through_the_same_gate() {
        assertEquals(ExternalAccess.SERVICE_DISABLED, ExternalAccess.decideOperation(ExternalAccessState(), caller))
        assertEquals(
            ExternalAccess.CONSENT_REQUIRED,
            ExternalAccess.decideOperation(ExternalAccessState(enabled = true), caller),
        )
        assertNull(
            ExternalAccess.decideOperation(
                ExternalAccessState(enabled = true, approved = setOf(caller)),
                caller,
            ),
        )
    }

    @Test
    fun confirm_rechecks_certificate_for_regular_callers() {
        val state = ExternalAccessState(
            enabled = true,
            approved = setOf(caller),
            targetMode = TargetMode.ALL,
        )
        assertEquals(false, ExternalAccess.isCallerValid(state, caller, "com.target", "changed"))
        assertEquals(false, ExternalAccess.isCallerValid(state, caller, "com.target", ""))
        assertEquals(true, ExternalAccess.isCallerValid(state, caller, "com.target", caller.certSha256))
    }

    @Test
    fun mcp_caller_uses_switch_and_approval_instead_of_certificate() {
        val state = ExternalAccessState(
            enabled = true,
            approved = setOf(ExternalAccess.mcpCaller),
            targetMode = TargetMode.ALL,
            mcpEnabled = true,
        )
        assertEquals(true, ExternalAccess.isCallerValid(state, ExternalAccess.mcpCaller, "com.target", ""))
        assertEquals(
            false,
            ExternalAccess.isCallerValid(
                state.copy(mcpEnabled = false),
                ExternalAccess.mcpCaller,
                "com.target",
                "",
            ),
        )
    }

    @Test
    fun confirm_rejects_revoked_or_out_of_scope_targets() {
        val state = ExternalAccessState(
            enabled = true,
            approved = setOf(caller),
            targetMode = TargetMode.WHITELIST,
            targetPackages = setOf("com.allowed"),
        )
        assertEquals(false, ExternalAccess.isCallerValid(state, caller, "com.other", caller.certSha256))
        assertEquals(
            false,
            ExternalAccess.isCallerValid(
                state.copy(approved = emptySet()),
                caller,
                "com.allowed",
                caller.certSha256,
            ),
        )
    }

    @Test
    fun pending_states_are_not_ok_success() {
        // ok 只在终态成功（done）时为 true；confirm/running 必须带码返回。
        val confirm = InstanceProtocol.operation("op1", "confirm", "工作", ExternalAccess.CONFIRM_REQUIRED)
        val running = InstanceProtocol.operation("op2", "running")
        val done = InstanceProtocol.operation("op3", "done", "ok")
        val failed = InstanceProtocol.operation("op4", "error", "boom", ExternalAccess.CANCELLED)
        assertEquals(false, org.json.JSONObject(confirm).getBoolean("ok"))
        assertEquals(ExternalAccess.CONFIRM_REQUIRED, org.json.JSONObject(confirm).getString("code"))
        assertEquals(false, org.json.JSONObject(running).getBoolean("ok"))
        assertEquals(ExternalAccess.RUNNING, org.json.JSONObject(running).getString("code"))
        assertEquals(true, org.json.JSONObject(done).getBoolean("ok"))
        assertEquals(false, org.json.JSONObject(failed).getBoolean("ok"))
        assertEquals(ExternalAccess.CANCELLED, org.json.JSONObject(failed).getString("code"))
    }

    /** 验收：AS-03.6。 */
    @Test
    fun backup_warnings_reach_the_finished_operation() {
        val codes = InstanceProtocol.warningCodes(
            listOf(
                tiiehenry.android.app.snapshot.archive.make.SnapshotWarning.SSAID_READ_FAILED,
                tiiehenry.android.app.snapshot.archive.make.SnapshotWarning.PERMISSIONS_READ_FAILED,
                tiiehenry.android.app.snapshot.archive.make.SnapshotWarning.UNINSTALL_FAILED,
            ),
        )
        assertEquals(listOf("SSAID_READ_FAILED", "PERMISSIONS_READ_FAILED"), codes)

        val done = org.json.JSONObject(InstanceProtocol.completedOperation("op", InstanceProtocol.okMessage("ok", codes)))
        assertEquals(true, done.getBoolean("ok"))
        assertEquals("done", done.getString("state"))
        val warnings = done.getJSONArray("warnings")
        assertEquals(listOf("SSAID_READ_FAILED", "PERMISSIONS_READ_FAILED"), List(warnings.length()) { warnings.getString(it) })

        val clean = org.json.JSONObject(InstanceProtocol.completedOperation("op", InstanceProtocol.okMessage("ok")))
        assertEquals(false, clean.has("warnings"))
        val failed = org.json.JSONObject(
            InstanceProtocol.completedOperation("op", InstanceProtocol.error(ExternalAccess.BUSY, "busy")),
        )
        assertEquals("error", failed.getString("state"))
        assertEquals(ExternalAccess.BUSY, failed.getString("code"))
        assertEquals(false, failed.has("warnings"))
    }

    @Test
    fun ambiguous_card_lists_candidate_groups() {
        val json = org.json.JSONObject(InstanceProtocol.ambiguous(listOf("g1" to "工作", "g2" to "生活")))
        assertEquals(ExternalAccess.AMBIGUOUS_CARD, json.getString("code"))
        val groups = json.getJSONArray("groups")
        assertEquals(2, groups.length())
        assertEquals("g1", groups.getJSONObject(0).getString("id"))
        assertEquals("生活", groups.getJSONObject(1).getString("name"))
    }

    @Test
    fun request_trims_external_id() {
        val request = InstanceProtocol.request("""{"method":"listInstances","externalId":" xai/acct-1 "}""")
        assertNotNull(request)
        assertEquals("xai/acct-1", request!!.externalId)
    }

    @Test
    fun bound_instance_only_accepts_its_external_id() {
        assertTrue(InstanceProtocol.ownsInstance("", "xai/acct-1"))
        assertTrue(InstanceProtocol.ownsInstance("xai/acct-1", "xai/acct-1"))
        assertFalse(InstanceProtocol.ownsInstance("xai/acct-1", ""))
        assertFalse(InstanceProtocol.ownsInstance("xai/acct-1", "xai/acct-2"))
    }

    @Test
    fun bind_requires_external_id_and_ownership() {
        assertFalse(InstanceProtocol.mayBind("", ""))
        assertTrue(InstanceProtocol.mayBind("", "xai/acct-1"))
        assertTrue(InstanceProtocol.mayBind("xai/acct-1", "xai/acct-1"))
        assertFalse(InstanceProtocol.mayBind("xai/acct-1", "xai/acct-2"))
        assertFalse(InstanceProtocol.mayBind("xai/acct-1", ""))
    }

    @Test
    fun unbind_only_clears_own_binding() {
        assertFalse(InstanceProtocol.mayUnbind("", ""))
        assertFalse(InstanceProtocol.mayUnbind("", "xai/acct-1"))
        assertFalse(InstanceProtocol.mayUnbind("xai/acct-1", ""))
        assertFalse(InstanceProtocol.mayUnbind("xai/acct-1", "xai/acct-2"))
        assertTrue(InstanceProtocol.mayUnbind("xai/acct-1", "xai/acct-1"))
    }

    @Test
    fun list_instances_hides_other_external_ids() {
        val instances = listOf(
            instance("unbound", ""),
            instance("mine", "e1"),
            instance("other", "e2"),
        )
        assertEquals(
            listOf("unbound", "mine"),
            InstanceProtocol.visibleInstances(instances, "e1").map { it.id },
        )
        assertEquals(
            listOf("unbound"),
            InstanceProtocol.visibleInstances(instances, "").map { it.id },
        )
    }

    @Test
    fun stale_confirmation_is_cancelled_on_poll() {
        val id = "op-stale"
        val t0 = System.currentTimeMillis()
        InstanceGateway.putOperation(id, caller, confirmOperation(id))
        assertTrue(InstanceConfirmations.putAt(id, pending(t0), t0) {})

        val waiting = JSONObject(InstanceGateway.poll(id, caller, t0 + InstanceConfirmations.PENDING_TTL_MS))
        assertEquals(ExternalAccess.CONFIRM_REQUIRED, waiting.getString("code"))

        val late = JSONObject(InstanceGateway.poll(id, caller, t0 + InstanceConfirmations.PENDING_TTL_MS + 1))
        assertEquals("error", late.getString("state"))
        assertEquals(ExternalAccess.CANCELLED, late.getString("code"))
        assertNull(InstanceConfirmations.take(id))
    }

    @Test
    fun poll_does_not_expire_another_callers_confirmation() {
        val id = "op-foreign"
        val t0 = System.currentTimeMillis()
        InstanceGateway.putOperation(id, caller, confirmOperation(id))
        InstanceConfirmations.putAt(id, pending(t0), t0) {}
        val other = CallerId("com.other", "def")

        val probe = JSONObject(InstanceGateway.poll(id, other, t0 + InstanceConfirmations.PENDING_TTL_MS + 1))
        assertEquals(ExternalAccess.FAILED, probe.getString("code"))
        assertNotNull(InstanceConfirmations.take(id))
    }

    @Test
    fun confirmed_switch_reports_running_until_result() {
        val id = "op-confirmed"
        val t0 = System.currentTimeMillis()
        InstanceGateway.putOperation(id, caller, confirmOperation(id))
        InstanceConfirmations.putAt(id, pending(t0), t0) {}

        assertNotNull(InstanceConfirmations.take(id))
        InstanceConfirmations.beginRestore(id, "restoring")
        assertNotNull(InstanceConfirmations.restoring(id))
        // A long restore outlasts the confirmation window; it must stay running.
        val running = JSONObject(InstanceGateway.poll(id, caller, t0 + InstanceConfirmations.PENDING_TTL_MS + 1))
        assertEquals("running", running.getString("state"))
        assertEquals(ExternalAccess.RUNNING, running.getString("code"))
        assertFalse(running.getBoolean("ok"))

        InstanceGateway.complete(id, "done", "ok")
        val done = JSONObject(InstanceGateway.poll(id, caller))
        assertEquals("done", done.getString("state"))
        assertTrue(done.getBoolean("ok"))
    }

    @Test
    fun confirm_data_differs_by_id() {
        assertEquals(InstanceConfirmations.confirmData("id-a"), InstanceConfirmations.confirmData("id-a"))
        assertTrue(InstanceConfirmations.confirmData("id-a") != InstanceConfirmations.confirmData("id-b"))
    }

    @Test
    fun background_activity_start_is_not_a_reachable_prompt() {
        assertTrue(InstanceConfirmations.promptReachable(notified = true, started = false, appVisible = false))
        assertTrue(InstanceConfirmations.promptReachable(notified = false, started = true, appVisible = true))
        assertFalse(InstanceConfirmations.promptReachable(notified = false, started = true, appVisible = false))
        assertFalse(InstanceConfirmations.promptReachable(notified = false, started = false, appVisible = true))
    }

    @Test
    fun mcp_status_reports_listen_failure() {
        val on = ExternalAccessState(
            enabled = true,
            approved = setOf(ExternalAccess.mcpCaller),
            mcpEnabled = true,
            mcpTokenHash = "hash",
        )
        assertEquals(McpStatus.Listening, ExternalRuntime.mcpStatus(on, listening = true, error = null))
        assertEquals(
            McpStatus.Failed("Permission denied"),
            ExternalRuntime.mcpStatus(on, listening = false, error = "Permission denied"),
        )
        assertEquals(McpStatus.Failed(""), ExternalRuntime.mcpStatus(on, listening = false, error = null))
        assertEquals(
            McpStatus.ServiceDisabled,
            ExternalRuntime.mcpStatus(on.copy(enabled = false), listening = false, error = null),
        )
        assertEquals(McpStatus.Off, ExternalRuntime.mcpStatus(on.copy(mcpEnabled = false), listening = false, error = null))
    }

    private fun confirmOperation(id: String) =
        InstanceProtocol.operation(id, "confirm", "工作", ExternalAccess.CONFIRM_REQUIRED)

    private fun pending(createdAt: Long) = InstanceConfirmations.Pending(
        caller = caller,
        packageName = "com.target",
        userId = 0,
        groupId = "g",
        instanceId = "work",
        instanceName = "工作",
        account = "",
        externalId = "",
        card = ArchivedApp(SnapGroup("g"), "/data/com.target", ""),
        createdAt = createdAt,
    )

    private fun instance(id: String, externalId: String) = AppInstance(
        id = id,
        name = id,
        account = "",
        note = "",
        createdAt = 0,
        updatedAt = 0,
        externalId = externalId,
    )
}
