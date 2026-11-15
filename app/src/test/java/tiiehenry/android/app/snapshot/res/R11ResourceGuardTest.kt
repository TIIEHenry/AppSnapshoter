package tiiehenry.android.app.snapshot.res
// 验收：AS-68.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** 备份排除和布局字面量落在 XML 里，单测没有 Android 运行时，只能读文件。 */
class R11ResourceGuardTest {

    @Test
    fun `backup rules exclude mmkv and the legacy external access prefs`() {
        val rules = resRoot()
        val extraction = rules.resolve("xml/data_extraction_rules.xml")
        val backup = rules.resolve("xml/backup_rules.xml")
        assertFalse(extraction.readText().contains("<!--"))
        assertFalse(backup.readText().contains("<!--"))
        val expected = setOf(
            "file" to "mmkv/",
            "sharedpref" to "external_instance_access.xml",
        )
        val extractionDoc = document(extraction)
        assertEquals(expected, excludes(section(extractionDoc, "cloud-backup")))
        assertEquals(expected, excludes(section(extractionDoc, "device-transfer")))
        assertEquals(expected, excludes(section(document(backup), "full-backup-content")))
    }

    @Test
    fun `layout literals have no han text except the registered unit suffixes`() {
        val layout = resRoot().resolve("layout")
        val files = layout.listFiles { file -> file.isFile && file.extension == "xml" }.orEmpty()
        assertTrue(files.isNotEmpty())
        val offenders = mutableListOf<String>()
        for (file in files) {
            for (match in literalAttr.findAll(file.readText())) {
                val value = match.groupValues[1]
                if (han.containsMatchIn(value) && value !in allowedHanLiterals) {
                    offenders.add("${file.name}: $value")
                }
            }
        }
        assertEquals(emptyList<String>(), offenders)
        val retention = layout.resolve("include_version_retention.xml").readText()
        assertTrue(retention.contains("""app:helperText="@string/retention_expiry_days_helper""""))
        assertTrue(retention.contains("""app:suffixText="个""""))
        assertTrue(retention.contains("""app:suffixText="天""""))
    }

    @Test
    fun `string names match across locales and the new copy is translated`() {
        val names = listOf("values", "values-zh-rCN", "values-en").map { locale ->
            stringNames(resRoot().resolve(locale))
        }
        assertEquals(names[0], names[1])
        assertEquals(names[0], names[2])
        assertEquals("0 = 不过期", stringValue("values", "retention_expiry_days_helper"))
        assertEquals("0 = 不过期", stringValue("values-zh-rCN", "retention_expiry_days_helper"))
        assertEquals("0 = never expires", stringValue("values-en", "retention_expiry_days_helper"))
        assertEquals("无法打开该用户的应用详情", stringValue("values", "app_details_user_unreachable"))
        assertEquals("无法打开该用户的应用详情", stringValue("values-zh-rCN", "app_details_user_unreachable"))
        assertEquals(
            "Cannot open app details for this user",
            stringValue("values-en", "app_details_user_unreachable"),
        )
    }

    private fun stringNames(localeDir: File): Set<String> {
        val names = mutableListOf<String>()
        val files = localeDir.listFiles { file ->
            file.isFile && file.name.startsWith("strings") && file.extension == "xml"
        }.orEmpty()
        assertTrue(files.isNotEmpty())
        for (file in files) {
            names += stringName.findAll(file.readText()).map { it.groupValues[1] }
        }
        assertEquals(names.size, names.toSet().size)
        return names.toSet()
    }

    private fun stringValue(locale: String, name: String): String {
        val text = resRoot().resolve("$locale/strings_r11.xml").readText()
        val match = Regex("""<string name="$name">([^<]*)</string>""").find(text)
        return match?.groupValues?.get(1) ?: error("$name missing in $locale/strings_r11.xml")
    }

    private fun document(file: File) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)

    private fun section(doc: org.w3c.dom.Document, tag: String): Element {
        val nodes = doc.getElementsByTagName(tag)
        assertEquals(tag, 1, nodes.length)
        return nodes.item(0) as Element
    }

    private fun excludes(parent: Element): Set<Pair<String, String>> {
        val found = linkedSetOf<Pair<String, String>>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child is Element && child.tagName == "exclude") {
                found.add(child.getAttribute("domain") to child.getAttribute("path"))
            }
        }
        return found
    }

    private fun resRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        repeat(8) {
            val direct = File(dir, "src/main/res")
            if (File(direct, "xml/backup_rules.xml").isFile) return direct
            val nested = File(dir, "app/src/main/res")
            if (File(nested, "xml/backup_rules.xml").isFile) return nested
            dir = dir.parentFile ?: return@repeat
        }
        error("app res not found from ${File(System.getProperty("user.dir")).absolutePath}")
    }

    private companion object {
        val literalAttr = Regex(
            """(?<![\w:])(?:android:text|android:hint|app:helperText|app:suffixText)\s*=\s*"([^"]*)"""",
        )
        val han = Regex("""\p{IsHan}""")
        val stringName = Regex("""<string\s+name="([^"]+)"""")
        val allowedHanLiterals = setOf("个", "天")
    }
}
