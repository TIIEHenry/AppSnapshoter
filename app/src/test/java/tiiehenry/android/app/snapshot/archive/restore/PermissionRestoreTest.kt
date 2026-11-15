package tiiehenry.android.app.snapshot.archive.restore
// 验收：AS-03.9。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验收：AS-03.3。 */
class PermissionRestoreTest {
    private fun write(
        permissions: List<ArchivedPermission>,
        fixedNames: MutableList<String> = mutableListOf(),
        uid: Int = 10086,
        userPresent: Boolean = true,
        resetAppOps: () -> Boolean = { true },
        setOpsMode: (Int, Int) -> Boolean = { _, _ -> true },
        grant: (String) -> Unit = {},
        revoke: (String) -> Unit = {},
        isUnchangeable: ((Throwable) -> Boolean)? = null,
        opNone: Int = -1,
    ): PermissionWriteReport = writeArchivedPermissions(
        permissions = permissions,
        fixedNames = fixedNames,
        uid = uid,
        userPresent = userPresent,
        packageName = "com.example",
        resetAppOps = resetAppOps,
        setOpsMode = setOpsMode,
        grant = grant,
        revoke = revoke,
        isUnchangeable = isUnchangeable ?: { error ->
            isUnchangeablePermissionType(error is android.os.RemoteException, error.message)
        },
        opNone = opNone,
    )

    private fun finish(
        permissions: List<ArchivedPermission>,
        fixedNames: MutableList<String> = mutableListOf(),
        uid: Int = 10086,
        userPresent: Boolean = true,
        resetAppOps: () -> Boolean = { true },
        setOpsMode: (Int, Int) -> Boolean = { _, _ -> true },
        grant: (String) -> Unit = {},
        revoke: (String) -> Unit = {},
        isUnchangeable: ((Throwable) -> Boolean)? = null,
        opNone: Int = -1,
        ssaid: () -> List<RestoreWarning> = { emptyList() },
        saveFixed: (List<String>) -> Unit = {},
        failureMessage: (List<String>, List<RestoreWarning>) -> String = { names, warnings ->
            val listed = names.joinToString(", ")
            if (warnings.isEmpty()) listed else listed + "\n" + warnings.joinToString("\n") { it.name }
        },
    ): List<RestoreWarning> = completePermissionRestore(
        writePermissions = {
            write(
                permissions, fixedNames, uid, userPresent, resetAppOps, setOpsMode,
                grant, revoke, isUnchangeable, opNone,
            )
        },
        writeSsaid = ssaid,
        saveFixed = saveFixed,
        failureMessage = failureMessage,
    )

    @Test fun `fixed permission still sets ops mode after reset`() {
        val events = mutableListOf<String>()
        write(
            permissions = listOf(
                ArchivedPermission("SYSTEM_ALERT_WINDOW", granted = true, op = 24, mode = 1),
                ArchivedPermission("CAMERA", granted = false, op = 26, mode = 2),
            ),
            fixedNames = mutableListOf("SYSTEM_ALERT_WINDOW"),
            resetAppOps = { events += "reset"; true },
            setOpsMode = { op, mode -> events += "mode:$op:$mode"; true },
            grant = { events += "grant:$it" },
            revoke = { events += "revoke:$it" },
        )
        assertEquals(listOf("reset", "mode:24:1", "mode:26:2", "revoke:CAMERA"), events)
    }

    @Test fun `op none does not set ops mode`() {
        val modes = mutableListOf<Int>()
        val grants = mutableListOf<String>()
        write(
            permissions = listOf(ArchivedPermission("INTERNET", granted = true, op = -1, mode = 0)),
            setOpsMode = { op, _ -> modes += op; true },
            grant = { grants += it },
        )
        assertTrue(modes.isEmpty())
        assertEquals(listOf("INTERNET"), grants)
    }

    @Test fun `set ops mode failure fails permission restore`() {
        val events = mutableListOf<String>()
        val error = assertThrows(PermissionRestoreException::class.java) {
            finish(
                permissions = listOf(
                    ArchivedPermission("CAMERA", granted = true, op = 26, mode = 1),
                    ArchivedPermission("RECORD_AUDIO", granted = true, op = 27, mode = 2),
                ),
                setOpsMode = { op, mode ->
                    events += "mode:$op:$mode"
                    if (op == 26) throw IllegalStateException("mode")
                    true
                },
                grant = { events += "grant:$it" },
            )
        }
        assertEquals(
            listOf("mode:26:1", "grant:CAMERA", "mode:27:2", "grant:RECORD_AUDIO"),
            events,
        )
        assertTrue(error.message, "CAMERA" in error.message.orEmpty())
        assertFalse(error.message.orEmpty().contains("RECORD_AUDIO"))
    }

    @Test fun `false reset app ops result fails permission restore`() {
        var granted = false
        assertThrows(IllegalStateException::class.java) {
            write(
                permissions = listOf(ArchivedPermission("CAMERA", granted = true, op = 26, mode = 1)),
                resetAppOps = { false },
                grant = { granted = true },
            )
        }
        assertFalse(granted)
    }

    @Test fun `false set ops mode result fails permission restore`() {
        var granted = false
        val error = assertThrows(PermissionRestoreException::class.java) {
            finish(
                permissions = listOf(ArchivedPermission("CAMERA", granted = true, op = 26, mode = 1)),
                setOpsMode = { _, _ -> false },
                grant = { granted = true },
            )
        }
        assertTrue(granted)
        assertTrue(error.message, "CAMERA" in error.message.orEmpty())
    }

    @Test fun `ordinary grant failure fails permission restore`() {
        val events = mutableListOf<String>()
        val error = assertThrows(PermissionRestoreException::class.java) {
            finish(
                permissions = listOf(ArchivedPermission("CAMERA", granted = true, op = 26, mode = 1)),
                resetAppOps = { events += "reset"; true },
                setOpsMode = { _, _ -> events += "mode"; true },
                grant = { events += "grant"; throw IllegalStateException("denied") },
            )
        }
        assertEquals(listOf("reset", "mode", "grant"), events)
        assertTrue(error.message, "CAMERA" in error.message.orEmpty())
    }

    @Test fun `non remote grant failure is not recorded as an unchangeable type`() {
        val fixed = mutableListOf<String>()
        val error = assertThrows(PermissionRestoreException::class.java) {
            finish(
                permissions = listOf(ArchivedPermission("READ", granted = true, op = 4, mode = 0)),
                fixedNames = fixed,
                grant = { throw IllegalStateException("not a changeable permission type") },
            )
        }
        assertTrue(fixed.isEmpty())
        assertTrue(error.message, "READ" in error.message.orEmpty())
    }

    @Test fun `unchangeable permission type is recorded after its mode is written`() {
        val events = mutableListOf<String>()
        val fixed = mutableListOf<String>()
        val report = write(
            permissions = listOf(ArchivedPermission("READ_PHONE_STATE", granted = true, op = 51, mode = 0)),
            fixedNames = fixed,
            resetAppOps = { events += "reset"; true },
            setOpsMode = { op, mode -> events += "mode:$op:$mode"; true },
            grant = {
                events += "grant:$it"
                throw IllegalStateException("not a changeable permission type")
            },
            isUnchangeable = { isUnchangeablePermissionType(true, it.message) },
        )
        assertEquals(listOf("reset", "mode:51:0", "grant:READ_PHONE_STATE"), events)
        assertEquals(listOf("READ_PHONE_STATE"), report.recordedFixed)
        assertTrue(report.failedNames.isEmpty())
        assertEquals(listOf("READ_PHONE_STATE"), fixed)
        assertTrue(isUnchangeablePermissionType(true, "not a changeable permission type"))
        assertFalse(isUnchangeablePermissionType(true, "denied"))
        assertFalse(isUnchangeablePermissionType(false, "not a changeable permission type"))
        assertFalse(isUnchangeablePermissionType(true, null))
    }

    @Test fun `empty permissions skip reset`() {
        var reset = false
        val report = write(
            permissions = emptyList(),
            uid = -1,
            userPresent = false,
            resetAppOps = { reset = true; true },
        )
        assertTrue(report.recordedFixed.isEmpty())
        assertTrue(report.failedNames.isEmpty())
        assertFalse(reset)
    }

    @Test fun `failed SSAID write-back is a warning, not a failure`() {
        assertEquals(listOf(RestoreWarning.SSAID_RESTORE_FAILED), restoreSsaid("abc") { false })
        assertEquals(listOf(RestoreWarning.SSAID_RESTORE_FAILED), restoreSsaid("abc") { error("binder") })
        assertTrue(restoreSsaid("abc") { it == "abc" }.isEmpty())
    }

    @Test fun `archive without SSAID skips the write`() {
        var written = false
        assertTrue(restoreSsaid("") { written = true; false }.isEmpty())
        assertTrue(restoreSsaid(null) { written = true; false }.isEmpty())
        assertFalse(written)
    }

    @Test fun `missing uid or user fails permission restore`() {
        val permission = listOf(ArchivedPermission("CAMERA", granted = true, op = 26, mode = 1))
        var reset = false
        assertThrows(IllegalStateException::class.java) {
            write(permissions = permission, uid = -1, userPresent = true, resetAppOps = { reset = true; true })
        }
        assertThrows(IllegalStateException::class.java) {
            write(permissions = permission, uid = 10, userPresent = false, resetAppOps = { reset = true; true })
        }
        assertFalse(reset)
    }

    /** 验收：r06-3。 */
    @Test fun `first grant failure still writes later permissions`() {
        val events = mutableListOf<String>()
        val error = assertThrows(PermissionRestoreException::class.java) {
            finish(
                permissions = listOf(
                    ArchivedPermission("CAMERA", granted = true, op = 26, mode = 1),
                    ArchivedPermission("RECORD_AUDIO", granted = true, op = 27, mode = 2),
                ),
                setOpsMode = { op, mode -> events += "mode:$op:$mode"; true },
                grant = {
                    events += "grant:$it"
                    if (it == "CAMERA") throw IllegalStateException("has not requested permission")
                },
            )
        }
        assertEquals(
            listOf("mode:26:1", "grant:CAMERA", "mode:27:2", "grant:RECORD_AUDIO"),
            events,
        )
        assertTrue(error.message, "CAMERA" in error.message.orEmpty())
        assertFalse(error.message.orEmpty().contains("RECORD_AUDIO"))
    }

    /** 验收：r06-3。 */
    @Test fun `failed ops mode still writes the following permissions`() {
        val events = mutableListOf<String>()
        val error = assertThrows(PermissionRestoreException::class.java) {
            finish(
                permissions = listOf(
                    ArchivedPermission("CAMERA", granted = true, op = 26, mode = 1),
                    ArchivedPermission("RECORD_AUDIO", granted = false, op = 27, mode = 2),
                ),
                setOpsMode = { op, mode ->
                    events += "mode:$op:$mode"
                    op != 26
                },
                grant = { events += "grant:$it" },
                revoke = { events += "revoke:$it" },
            )
        }
        assertEquals(
            listOf("mode:26:1", "grant:CAMERA", "mode:27:2", "revoke:RECORD_AUDIO"),
            events,
        )
        assertTrue(error.message, "CAMERA" in error.message.orEmpty())
        assertFalse(error.message.orEmpty().contains("RECORD_AUDIO"))
    }

    /** 验收：r06-3。 */
    @Test fun `permission write failure still restores SSAID and keeps the warning`() {
        val order = mutableListOf<String>()
        val error = assertThrows(PermissionRestoreException::class.java) {
            finish(
                permissions = listOf(
                    ArchivedPermission("POST_NOTIFICATIONS", granted = true, op = 11, mode = 0),
                ),
                setOpsMode = { _, _ -> order += "mode"; true },
                grant = {
                    order += "grant:$it"
                    throw IllegalStateException("Unknown permission")
                },
                ssaid = { order += "ssaid"; listOf(RestoreWarning.SSAID_RESTORE_FAILED) },
                saveFixed = { order += "save" },
            )
        }
        assertEquals(listOf("mode", "grant:POST_NOTIFICATIONS", "ssaid", "save"), order)
        assertEquals(listOf(RestoreWarning.SSAID_RESTORE_FAILED), error.warnings)
        assertTrue(error.message, "POST_NOTIFICATIONS" in error.message.orEmpty())
        assertTrue(error.message, "SSAID_RESTORE_FAILED" in error.message.orEmpty())
    }

    /** 验收：r06-3。 */
    @Test fun `reset failure stops before SSAID`() {
        var granted = false
        var ssaid = false
        assertThrows(IllegalStateException::class.java) {
            finish(
                permissions = listOf(ArchivedPermission("CAMERA", granted = true, op = 26, mode = 1)),
                resetAppOps = { false },
                grant = { granted = true },
                ssaid = { ssaid = true; emptyList() },
            )
        }
        assertFalse(granted)
        assertFalse(ssaid)
    }

    /** 验收：r06-3。 */
    @Test fun `ssaid warning alone does not fail permission restore`() {
        var saved = false
        val warnings = finish(
            permissions = listOf(ArchivedPermission("CAMERA", granted = true, op = 26, mode = 1)),
            ssaid = { listOf(RestoreWarning.SSAID_RESTORE_FAILED) },
            saveFixed = { saved = true },
        )
        assertEquals(listOf(RestoreWarning.SSAID_RESTORE_FAILED), warnings)
        assertTrue(saved)
    }

    /** 验收：r06-3。 */
    @Test fun `newly fixed permissions are saved before the failure is thrown`() {
        val fixed = mutableListOf<String>()
        var saved: List<String>? = null
        val error = assertThrows(PermissionRestoreException::class.java) {
            finish(
                permissions = listOf(
                    ArchivedPermission("READ_PHONE_STATE", granted = true, op = 51, mode = 0),
                    ArchivedPermission("CAMERA", granted = true, op = 26, mode = 1),
                ),
                fixedNames = fixed,
                grant = {
                    if (it == "READ_PHONE_STATE") {
                        throw IllegalStateException("not a changeable permission type")
                    }
                    throw IllegalStateException("Unknown permission")
                },
                isUnchangeable = { isUnchangeablePermissionType(true, it.message) },
                saveFixed = { saved = it.toList() },
            )
        }
        assertEquals(listOf("READ_PHONE_STATE"), saved)
        assertEquals(listOf("READ_PHONE_STATE"), fixed)
        assertTrue(error.message, "CAMERA" in error.message.orEmpty())
        assertFalse(error.message.orEmpty().contains("READ_PHONE_STATE"))
    }

    /** 验收：r06-3。 */
    @Test fun `empty permission list still writes SSAID`() {
        var ssaid = false
        val warnings = finish(
            permissions = emptyList(),
            uid = -1,
            userPresent = false,
            ssaid = { ssaid = true; emptyList() },
        )
        assertTrue(ssaid)
        assertTrue(warnings.isEmpty())
    }
}
