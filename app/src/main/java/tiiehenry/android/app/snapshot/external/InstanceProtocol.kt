package tiiehenry.android.app.snapshot.external

import org.json.JSONArray
import org.json.JSONObject
import tiiehenry.android.app.snapshot.archive.make.SnapshotWarning
import tiiehenry.android.app.snapshot.instance.AppInstance

data class InstanceRequest(
    val method: String,
    val packageName: String,
    val userId: Int,
    val groupId: String,
    val instanceId: String,
    val name: String,
    val account: String,
    val note: String,
    val operationId: String,
    val externalId: String,
)

object InstanceProtocol {
    /**
     * 未绑定的实例对所有已授权调用方开放；已绑定的实例只属于写入该
     * externalId 的调用方。归属不匹配时按不存在处理，避免暴露绑定信息。
     */
    fun ownsInstance(instanceExternalId: String, callerExternalId: String): Boolean =
        instanceExternalId.isEmpty() || instanceExternalId == callerExternalId

    /** 绑定必须写入非空 externalId，且实例未绑定或已属于同一调用方。 */
    fun mayBind(instanceExternalId: String, callerExternalId: String): Boolean =
        callerExternalId.isNotEmpty() && ownsInstance(instanceExternalId, callerExternalId)

    /** 解绑只清自己的绑定；未绑定实例或空 externalId 都按不存在处理。 */
    fun mayUnbind(instanceExternalId: String, callerExternalId: String): Boolean =
        callerExternalId.isNotEmpty() && instanceExternalId == callerExternalId

    /** Unbound instances stay visible; bound ones only to their owning external id. */
    fun visibleInstances(instances: List<AppInstance>, externalId: String): List<AppInstance> =
        instances.filter { it.externalId.isEmpty() || it.externalId == externalId }

    fun request(json: String): InstanceRequest? {
        val obj = try {
            JSONObject(json)
        } catch (e: Exception) {
            return null
        }
        val method = obj.optString("method")
        if (method.isEmpty()) return null
        return InstanceRequest(
            method = method,
            packageName = obj.optString("packageName"),
            userId = obj.optInt("userId"),
            groupId = obj.optString("groupId"),
            instanceId = obj.optString("instanceId"),
            name = obj.optString("name"),
            account = obj.optString("account"),
            note = obj.optString("note"),
            operationId = obj.optString("operationId"),
            // 只去首尾空白。超长和控制字符留到写入时由 InstanceNames.normalizeExternalId 拒绝。
            externalId = obj.optString("externalId").trim(),
        )
    }

    fun okMessage(message: String, warnings: List<String> = emptyList()): String =
        JSONObject().put("ok", true).put("message", message).putWarnings(warnings).toString()

    /** 对外的告警码是契约的一部分，不随内部枚举改名。实例备份不执行卸载，没有对应的码。 */
    fun warningCodes(warnings: List<SnapshotWarning>): List<String> = warnings.mapNotNull {
        when (it) {
            SnapshotWarning.SSAID_READ_FAILED -> "SSAID_READ_FAILED"
            SnapshotWarning.PERMISSIONS_READ_FAILED -> "PERMISSIONS_READ_FAILED"
            SnapshotWarning.UNINSTALL_FAILED -> null
        }
    }

    /** 旧调用方不认识 `warnings`，没有告警时不写这个字段。 */
    private fun JSONObject.putWarnings(warnings: List<String>): JSONObject =
        if (warnings.isEmpty()) this else put("warnings", JSONArray(warnings))

    /** 后台操作结束时把 [result]（`perform` 的返回）转成终态操作记录。 */
    fun completedOperation(id: String, result: String): String {
        val parsed = runCatching { JSONObject(result) }.getOrNull()
            ?: return operation(id, "error", "", ExternalAccess.FAILED)
        if (parsed.optBoolean("ok", false)) {
            val warnings = parsed.optJSONArray("warnings")
                ?.let { array -> List(array.length()) { array.optString(it) } }
                .orEmpty()
            return operation(id, "done", parsed.optString("message"), warnings = warnings)
        }
        return operation(
            id,
            "error",
            parsed.optString("message"),
            parsed.optString("code").ifEmpty { ExternalAccess.FAILED },
        )
    }

    fun error(code: String, message: String = "", operationId: String = ""): String =
        JSONObject().put("ok", false).put("code", code).put("message", message).put("operationId", operationId).toString()

    /** AMBIGUOUS_CARD 时带上候选分组（id + 名称），调用方才能补 groupId 重试，而不是死胡同。 */
    fun ambiguous(groups: List<Pair<String, String>>): String =
        JSONObject()
            .put("ok", false)
            .put("code", ExternalAccess.AMBIGUOUS_CARD)
            .put("message", "")
            .put("operationId", "")
            .put("groups", JSONArray(groups.map { (id, name) -> JSONObject().put("id", id).put("name", name) }))
            .toString()

    fun instances(rows: List<JSONObject>): String =
        JSONObject().put("ok", true).put("instances", JSONArray(rows)).toString()

    /**
     * ok 仅在终态成功（state == "done"）时为 true。
     * 挂起态（running / confirm）用 ok:false + code（RUNNING / CONFIRM_REQUIRED）+ operationId，
     * 调用方拿 operationId 轮询 getOperation，直到 done 或 error，避免把「已受理」当成「已完成」。
     */
    fun operation(
        id: String,
        state: String,
        message: String = "",
        code: String = "",
        warnings: List<String> = emptyList(),
    ): String {
        val resolvedCode = when {
            code.isNotEmpty() -> code
            state == "confirm" -> ExternalAccess.CONFIRM_REQUIRED
            state == "running" -> ExternalAccess.RUNNING
            state == "error" -> ExternalAccess.FAILED
            else -> ""
        }
        return JSONObject()
            .put("ok", state == "done")
            .put("operationId", id)
            .put("state", state)
            .put("message", message)
            .put("code", resolvedCode)
            .putWarnings(warnings)
            .toString()
    }

    fun instanceRow(
        id: String,
        name: String,
        account: String,
        note: String,
        externalId: String,
        updatedAt: Long,
    ): JSONObject =
        JSONObject()
            .put("id", id)
            .put("name", name)
            .put("account", account)
            .put("note", note)
            .put("externalId", externalId)
            .put("updatedAt", updatedAt)
}
