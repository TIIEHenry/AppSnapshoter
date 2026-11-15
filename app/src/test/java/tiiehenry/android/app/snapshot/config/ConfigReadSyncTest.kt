package tiiehenry.android.app.snapshot.config
// 验收：AS-59.1、AS-60.1、AS-61.1、AS-62.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/** r08-1 至 r08-4 的新增 JVM 用例。 */
class ConfigReadSyncTest : ConfigJvmTest() {
    @Test
    fun `content version changes with bytes and ignores mtime`() {
        val file = temporaryFolder.newFile("version.json")
        file.writeText("alpha")
        val first = ConfigFileStore.read(file) { it }
        assertFalse(first.failed)
        assertEquals(ConfigFileStore.digest("alpha"), first.version)

        assertTrue(file.setLastModified(file.lastModified() + 60_000))
        val touched = ConfigFileStore.read(file) { it }
        assertEquals(first.version, touched.version)

        file.writeText("beta")
        val changed = ConfigFileStore.read(file) { it }
        assertFalse(first.version == changed.version)
    }

    @Test
    fun `an existing empty file is a read failure`() {
        val file = temporaryFolder.newFile("empty.json")
        file.writeBytes(ByteArray(0))
        val read = ConfigFileStore.read(file) { GroupConfigData.fromJson(it) }
        assertTrue(read.failed)
        assertNull(read.value)
        assertEquals(ConfigFileStore.digest(ByteArray(0)), read.version)

        val absent = ConfigFileStore.read(File(file.parentFile, "missing.json")) {
            GroupConfigData.fromJson(it)
        }
        assertFalse(absent.failed)
        assertNull(absent.version)
    }

    @Test
    fun `sync failure leaves the target unchanged and removes the temp file`() {
        val dir = temporaryFolder.newFolder("sync-fail")
        val file = File(dir, "group.json")
        file.writeText("old")
        ConfigFileStore.syncTemp = { throw IOException("sync") }

        assertThrows(IOException::class.java) { ConfigFileStore.write(file, "new") }

        assertEquals("old", file.readText())
        assertNoTempFiles(dir)
    }

    @Test
    fun `write hook order is write then sync then replace`() {
        val order = mutableListOf<String>()
        val previousWrite = ConfigFileStore.writeTemp
        val previousSync = ConfigFileStore.syncTemp
        val previousReplace = ConfigFileStore.replaceTemp
        ConfigFileStore.writeTemp = { file, content ->
            order += "write"
            previousWrite(file, content)
        }
        ConfigFileStore.syncTemp = { output ->
            order += "sync"
            previousSync(output)
        }
        ConfigFileStore.replaceTemp = { temp, target ->
            order += "replace"
            previousReplace(temp, target)
        }
        val file = temporaryFolder.newFile("order.json")
        file.writeText("old")

        ConfigFileStore.write(file, "new")

        assertEquals(listOf("write", "sync", "replace"), order)
        assertEquals("new", file.readText())
    }

    @Test
    fun `reloadIfChanged sees an external items json and ignores an unchanged file`() {
        val dir = temporaryFolder.newFolder("reload")
        writeValidGroup(dir)
        val config = groupConfig(dir)
        assertFalse(config.reloadIfChanged())

        val items = File(dir, ConfigFiles.SHOT_CONFIG_FILE)
        assertTrue(items.setLastModified(items.lastModified() + 120_000))
        assertFalse(config.reloadIfChanged())

        items.writeText("""{"enabled":true,"items":["obb"]}""")
        File(dir, ConfigFiles.EXCLUDE_CONFIG_FILE).writeText("""{"user":["new/**"]}""")
        assertTrue(config.reloadIfChanged())
        assertEquals(setOf("obb"), config.shotConfig.items)
        assertEquals(listOf("new/**"), config.excludeConfig.getExcludePatternsForItem("user"))
    }

    @Test
    fun `addToLockedList keeps an external group name and lock list`() {
        val dir = temporaryFolder.newFolder("external-lock")
        writeValidGroup(dir)
        val config = groupConfig(dir)
        File(dir, ConfigFiles.GROUP_CONFIG_FILE).writeText(
            """{"name":"External","lockedList":["com.external"]}"""
        )

        config.addToLockedList("com.added")

        val saved = GroupConfigData.fromJson(File(dir, ConfigFiles.GROUP_CONFIG_FILE).readText())
        assertEquals("External", saved.name)
        assertEquals(listOf("com.external", "com.added"), saved.lockedList)
        assertTrue(config.isLocked("com.external"))
        assertTrue(config.isLocked("com.added"))
        assertFalse(config.isLocked("com.old"))
    }

    @Test
    fun `addToLockedList rolls back memory when replace fails`() {
        val dir = temporaryFolder.newFolder("lock-rollback")
        writeValidGroup(dir)
        val config = groupConfig(dir)
        val before = File(dir, ConfigFiles.GROUP_CONFIG_FILE).readBytes()
        ConfigFileStore.replaceTemp = { _, _ -> throw IOException("replace") }

        assertThrows(IOException::class.java) { config.addToLockedList("com.new") }

        assertFalse(config.isLocked("com.new"))
        assertTrue(config.isLocked("com.old"))
        assertTrue(before.contentEquals(File(dir, ConfigFiles.GROUP_CONFIG_FILE).readBytes()))
        assertNoTempFiles(dir)
    }

    @Test
    fun `saveContents keeps memory and files when the write fails`() {
        val dir = temporaryFolder.newFolder("save-contents")
        writeValidGroup(dir)
        val config = groupConfig(dir)
        val before = snapshotFiles(dir, GROUP_CONFIG_FILE_NAMES)
        ConfigFileStore.replaceTemp = { _, _ -> throw IOException("replace") }
        val replacement = GroupConfigData()
        replacement.name = "Nope"

        assertThrows(IOException::class.java) {
            config.saveContents(replacement, ShotConfig(), ExcludeConfig(), ActionConfig())
        }

        assertEquals("Old", config.groupConfigData.name)
        assertTrue(config.isLocked("com.old"))
        assertSnapshot(dir, before)
        assertNoTempFiles(dir)
    }

    @Test
    fun `update keeps an external name and accent and applies the new group order`() {
        val file = File(globalRoot, ConfigFiles.GROUP_SET_CONFIG_FILE)
        file.writeText("""{"name":"Old","accentColor":"#FF000001","groupOrder":["a"]}""")
        val config = GroupSetConfig("set", MemoryConfigPrefs())
        file.writeText("""{"name":"New","accentColor":"#FF000002","groupOrder":["a"]}""")

        config.update { data ->
            data.groupOrder = arrayListOf("a", "b")
        }

        val saved = GroupSetConfigData.fromJson(file.readText())
        assertEquals("New", saved.name)
        assertEquals("#FF000002", saved.accentColor)
        assertEquals(listOf("a", "b"), saved.groupOrder)
        assertEquals(0xFF000002.toInt(), config.accentColor)
    }

    @Test
    fun `zero byte groupset json is a read failure and does not clear the accent`() {
        val prefs = MemoryConfigPrefs()
        val stored = 0xFF000009.toInt()
        prefs.encode(GroupSetConfig.KEY_ACCENT_COLOR, stored)
        val file = File(globalRoot, ConfigFiles.GROUP_SET_CONFIG_FILE)
        file.writeBytes(ByteArray(0))
        val config = GroupSetConfig("empty-set", prefs)

        assertTrue(config.readFailed)
        assertEquals(listOf(ConfigFiles.GROUP_SET_CONFIG_FILE), config.readFailedFiles)
        assertEquals(stored, config.accentColor)
        assertThrows(IllegalStateException::class.java) { config.save() }
        assertEquals(0L, file.length())
        assertEquals(stored, prefs.decodeInt(GroupSetConfig.KEY_ACCENT_COLOR, 0))
        assertNoTempFiles(globalRoot)
    }

    @Test
    fun `zero byte group and exclude files are read failures and save is refused`() {
        val dir = temporaryFolder.newFolder("zero-group")
        writeValidGroup(dir)
        File(dir, ConfigFiles.GROUP_CONFIG_FILE).writeBytes(ByteArray(0))
        File(dir, ConfigFiles.EXCLUDE_CONFIG_FILE).writeBytes(ByteArray(0))
        val before = snapshotFiles(dir, GROUP_CONFIG_FILE_NAMES)
        val config = groupConfig(dir, "zero")

        assertTrue(config.readFailed)
        assertTrue(config.readFailedFiles.contains(ConfigFiles.GROUP_CONFIG_FILE))
        assertTrue(config.readFailedFiles.contains(ConfigFiles.EXCLUDE_CONFIG_FILE))
        assertThrows(IllegalStateException::class.java) { config.save() }
        assertSnapshot(dir, before)
        assertNoTempFiles(dir)
    }

    @Test
    fun `null compress algorithm becomes empty and compress level stays 12`() {
        val config = ActionConfig.fromJson("""{"compressAlgorithm":null,"compressLevel":12}""")
        assertEquals("", config.compressAlgorithm)
        assertFalse(config.hasCompressAlgorithm())
        assertEquals(12, config.compressLevel)
        config.setCompressAlgorithm(null)
        assertEquals("", config.compressAlgorithm)
    }

    @Test
    fun `exclude config drops null keys values and list elements`() {
        val config = ExcludeConfig.fromJson("""{"data":null,"user":[null,"a/**"]}""")
        val map = config.itemExcludePatternsMap
        assertFalse(map.containsKey("data"))
        assertEquals(listOf("a/**"), map["user"])
        assertEquals(listOf("a/**"), config.getExcludePatternsForItem("user"))
        val patterns = config.allExcludePatterns
        assertEquals(listOf("a/**"), patterns)
        val copy = config.copy()
        assertFalse(copy.itemExcludePatternsMap.containsKey("data"))
        assertEquals(listOf("a/**"), copy.getExcludePatternsForItem("user"))
        val json = config.toJson()
        assertFalse(json.contains("null"))
        assertFalse(json.contains("data"))
    }

    @Test
    fun `rejectIfUnreadable names the failed files`() {
        ConfigReadGate.rejectIfUnreadable(FakeRead(false, emptyList()))
        val error = assertThrows(ConfigReadFailedException::class.java) {
            ConfigReadGate.rejectIfUnreadable(
                FakeRead(false, listOf("ignored.json")),
                FakeRead(true, listOf("group.json")),
                FakeRead(true, listOf("items.json", "group.json")),
            )
        }
        assertTrue(error is IllegalStateException)
        val message = error.message ?: ""
        assertTrue(message.contains("group.json"))
        assertTrue(message.contains("items.json"))
        assertFalse(message.contains("ignored.json"))
    }

    @Test
    fun `getConfig returns the same instance with externally rewritten items`() {
        val pkg = "com.example.external"
        val dir = appCanonical(globalRoot, pkg, 0)
        dir.mkdirs()
        File(dir, ConfigFiles.SHOT_CONFIG_FILE).writeText("""{"enabled":true,"items":["data"]}""")
        val manager = AppConfigManager.getInstance()
        val first = manager.getConfig(pkg, 0)
        assertEquals(setOf("data"), first.shotConfig.items)

        File(dir, ConfigFiles.SHOT_CONFIG_FILE).writeText("""{"enabled":true,"items":["obb"]}""")
        val second = manager.getConfig(pkg, 0)

        assertTrue(second === first)
        assertEquals(setOf("obb"), second.shotConfig.items)
        assertFalse(second.readFailed)
    }

    @Test
    fun `hasStoredRootPath is false for a missing or blank path`() {
        assertFalse(GroupSetConfig("missing-root", MemoryConfigPrefs()).hasStoredRootPath)
        val blank = MemoryConfigPrefs()
        blank.encode(GroupSetConfig.KEY_ROOT_PATH, "   ")
        assertFalse(GroupSetConfig("blank-root", blank).hasStoredRootPath)
        val stored = MemoryConfigPrefs()
        val dir = temporaryFolder.newFolder("stored-root")
        stored.encode(GroupSetConfig.KEY_ROOT_PATH, dir.absolutePath)
        assertTrue(GroupSetConfig("stored-root", stored).hasStoredRootPath)
    }

    private fun writeValidGroup(dir: File) {
        writeGroupFiles(
            dir,
            items = """{"enabled":true,"items":["data"]}""",
            excludes = """{"user":["old/**"]}""",
            action = """{"compressLevel":12}""",
            group = """{"name":"Old","lockedList":["com.old"]}""",
        )
    }

    private fun groupConfig(dir: File, id: String = "g"): GroupConfig {
        val prefs = MemoryConfigPrefs()
        prefs.encode(GroupConfig.KEY_ROOT_PATH, dir.absolutePath)
        return GroupConfig(id, prefs)
    }

    private class FakeRead(
        override val readFailed: Boolean,
        override val readFailedFiles: List<String>,
    ) : ConfigReadState
}
