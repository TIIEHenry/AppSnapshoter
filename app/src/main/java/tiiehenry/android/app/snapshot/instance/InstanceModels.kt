package tiiehenry.android.app.snapshot.instance

import com.alibaba.fastjson2.JSON
import tiiehenry.android.app.snapshot.archive.make.SnapshotWarning
import java.util.UUID

data class AppInstance(
    val id: String,
    val name: String,
    val account: String,
    val note: String,
    val createdAt: Long,
    val updatedAt: Long,
    val externalId: String = "",
)

data class InstanceInfo(
    val name: String,
    val account: String,
    val note: String,
    val externalId: String = "",
)

object InstanceError {
    const val FAILED = "FAILED"
    const val BUSY = "BUSY"
    const val NOT_FOUND = "INSTANCE_NOT_FOUND"
    const val VALIDATION = "VALIDATION"
    const val DELETE_FAILED = "DELETE_FAILED"
    const val RESTORE_FAILED = "RESTORE_FAILED"
    const val META_WRITE_FAILED = "META_WRITE_FAILED"
    const val SLOT_INVALID = "SLOT_INVALID"
}

/** 备份已提交；[message] 已带上 [warnings] 的文案。 */
data class InstanceBackupResult(
    val message: String,
    val warnings: List<SnapshotWarning>,
)

class InstanceException(
    message: String,
    val code: String = InstanceError.FAILED,
) : Exception(message)

object InstanceNames {
    private val idPattern = Regex("^[a-zA-Z0-9_-]{1,64}$")

    fun isSlotId(name: String): Boolean = idPattern.matches(name)

    /** `instances/` 下的正式目录名就是 id。临时目录带后缀，不另算一份备份。 */
    fun baseId(dirName: String): String? {
        if (isSlotId(dirName)) return dirName
        val id = when {
            dirName.endsWith(InstancePaths.COMMITTING_SUFFIX) ->
                dirName.removeSuffix(InstancePaths.COMMITTING_SUFFIX)
            dirName.endsWith(InstancePaths.PREVIOUS_SUFFIX) ->
                dirName.removeSuffix(InstancePaths.PREVIOUS_SUFFIX)
            else -> return null
        }
        return id.takeIf { isSlotId(it) }
    }

    fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

    fun check(
        nameRaw: String,
        accountRaw: String,
        noteRaw: String,
        existing: List<AppInstance>,
        exceptId: String?,
        externalIdRaw: String = "",
    ): InstanceInfoCheck {
        val name = normalize(nameRaw, max = 40, required = true)
            ?: return InstanceInfoCheck.NameInvalid
        val account = normalize(accountRaw, max = 80, required = false)
            ?: return InstanceInfoCheck.AccountInvalid
        val note = normalize(noteRaw, max = 200, required = false)
            ?: return InstanceInfoCheck.NoteInvalid
        val externalId = normalizeExternalId(externalIdRaw)
            ?: return InstanceInfoCheck.ExternalInvalid
        val others = existing.filter { it.id != exceptId }
        if (others.any { it.name == name }) return InstanceInfoCheck.NameTaken
        if (account.isNotEmpty() && others.any { it.account == account }) {
            return InstanceInfoCheck.AccountTaken
        }
        if (externalId.isNotEmpty() && others.any { it.externalId == externalId }) {
            return InstanceInfoCheck.ExternalTaken
        }
        return InstanceInfoCheck.Ok(InstanceInfo(name, account, note, externalId))
    }

    /**
     * 外部绑定编号不套用名称的字符规则。去首尾空白；空串表示未绑定；
     * 超过 80 个字符或含 ISO 控制字符（含换行）则无效。允许 `/` 和反斜杠。
     */
    fun normalizeExternalId(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        if (text.length > 80) return null
        if (text.any { it.isISOControl() }) return null
        return text
    }

    private fun normalize(raw: String, max: Int, required: Boolean): String? {
        val text = raw.trim()
        if (text.isEmpty()) return if (required) null else ""
        if (text.length > max) return null
        if (text.contains('/') || text.contains('\\') || text.contains('\n')) return null
        return text
    }
}

sealed class InstanceInfoCheck {
    data class Ok(val info: InstanceInfo) : InstanceInfoCheck()
    data object NameInvalid : InstanceInfoCheck()
    data object AccountInvalid : InstanceInfoCheck()
    data object NoteInvalid : InstanceInfoCheck()
    data object NameTaken : InstanceInfoCheck()
    data object AccountTaken : InstanceInfoCheck()
    data object ExternalInvalid : InstanceInfoCheck()
    data object ExternalTaken : InstanceInfoCheck()
}

object InstanceMeta {
    fun encode(instance: AppInstance): String {
        return JSON.toJSONString(
            mapOf(
                "id" to instance.id,
                "name" to instance.name,
                "account" to instance.account,
                "note" to instance.note,
                "externalId" to instance.externalId,
                "createdAt" to instance.createdAt,
                "updatedAt" to instance.updatedAt,
            )
        )
    }

    fun decode(json: String): AppInstance? {
        return try {
            val obj = JSON.parseObject(json) ?: return null
            val id = obj.getString("id") ?: return null
            val name = obj.getString("name") ?: return null
            if (!InstanceNames.isSlotId(id)) return null
            if (name.isEmpty()) return null
            AppInstance(
                id = id,
                name = name,
                account = obj.getString("account").orEmpty(),
                note = obj.getString("note").orEmpty(),
                externalId = obj.getString("externalId").orEmpty(),
                createdAt = obj.getLongValue("createdAt"),
                updatedAt = obj.getLongValue("updatedAt"),
            )
        } catch (e: Exception) {
            null
        }
    }
}
