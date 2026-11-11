package tiiehenry.android.snapshot.provider.service.handler

import com.android.internal.util.BinaryXmlSerializer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64

/** 验收：AS-03.5、AS-03.8。 */
class SsaidXmlTest {

    private val userKey = "9F3C61D2A0B84E7795C1D3E5F7A9B1C3D5E7F9A1B3C5D7E9F1A3B5C7D9E1F3A5"

    /** What system_server's FastXmlSerializer writes for an SSAID table it never versioned. */
    private val systemText = """
        <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
        <settings version="-1">
        <setting id="0" name="userkey" value="$userKey" package="android" defaultValue="$userKey" defaultSysSet="true" tag="null" />
        <setting id="3" name="10123" value="1a2b3c4d5e6f7081" package="com.example.one" defaultValue="1a2b3c4d5e6f7081" defaultSysSet="false" tag="null" />
        <setting id="5" name="10372" value="0011223344556677" package="tiiehenry.snapshot.verify.dummy" defaultValue="0011223344556677" defaultSysSet="false" tag="null" preserve_in_restore="true" />
        </settings>
        <namespaceHashes />

    """.trimIndent()

    private fun put(original: ByteArray?, name: String, value: String, pkg: String, binaryWhenNew: Boolean = false) =
        SsaidXml.put(original, name, value, pkg, binaryWhenNew)

    @Test fun `editing one entry keeps the version, the null tags and every other entry byte for byte`() {
        val out = put(systemText.toByteArray(), "10372", "8899aabbccddeeff", "tiiehenry.snapshot.verify.dummy")!!

        val expected = systemText.lines().map { line ->
            if ("name=\"10372\"" !in line) line else
                """<setting id="6" name="10372" value="8899aabbccddeeff" package="tiiehenry.snapshot.verify.dummy" defaultValue="8899aabbccddeeff" defaultSysSet="false" tag="null" preserve_in_restore="true" />"""
        }
        assertEquals(expected, String(out).lines())
        assertFalse(SsaidXml.isBinary(out))
    }

    @Test fun `a new entry at version -1 is written in the old encoding with a null tag`() {
        val out = String(put(systemText.toByteArray(), "10400", "fedcba9876543210", "com.example.new")!!)

        assertTrue(out, "<settings version=\"-1\">" in out)
        assertTrue(
            out,
            """<setting id="6" name="10400" value="fedcba9876543210" package="com.example.new" defaultValue="fedcba9876543210" defaultSysSet="false" tag="null" />
</settings>""" in out,
        )
        systemText.lines().filter { it.startsWith("<setting ") }.forEach { assertTrue(it, it in out) }
    }

    @Test fun `the same value for the same package needs no write`() {
        assertNull(put(systemText.toByteArray(), "10123", "1a2b3c4d5e6f7081", "com.example.one"))
    }

    @Test fun `the same value under another package is rewritten`() {
        val out = String(put(systemText.toByteArray(), "10123", "1a2b3c4d5e6f7081", "com.example.renamed")!!)
        assertTrue(out, "name=\"10123\" value=\"1a2b3c4d5e6f7081\" package=\"com.example.renamed\"" in out)
    }

    @Test fun `read decodes the old encoding`() {
        val bytes = systemText.replace("value=\"1a2b3c4d5e6f7081\" package", "value=\"null\" package").toByteArray()
        assertEquals(userKey, SsaidXml.read(bytes, "userkey"))
        assertEquals("0011223344556677", SsaidXml.read(bytes, "10372"))
        assertNull(SsaidXml.read(bytes, "10123"))
        assertNull(SsaidXml.read(bytes, "99999"))
        assertNull(SsaidXml.read(ByteArray(0), "10372"))
    }

    @Test fun `read decodes a Base64 value from version 121`() {
        val raw = "ab\u0001"
        val utf16 = ByteArray(raw.length * 2) { i -> if (i % 2 == 0) (raw[i / 2].code shr 8).toByte() else raw[i / 2].code.toByte() }
        val xml = """
            <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <settings version="121">
            <setting id="1" name="10123" valueBase64="${Base64.getEncoder().encodeToString(utf16)}" package="p" />
            </settings>
        """.trimIndent()
        assertEquals(raw, SsaidXml.read(xml.toByteArray(), "10123"))
    }

    @Test fun `a missing or empty file starts at version 121 without a null tag`() {
        for (original in listOf(null, ByteArray(0))) {
            val out = String(put(original, "10123", "1a2b3c4d5e6f7081", "com.example.one")!!)
            assertTrue(out, "<settings version=\"121\">" in out)
            assertTrue(out, "defaultSysSet=\"false\" />" in out)
            assertFalse(out, "tag=" in out)
            assertEquals("1a2b3c4d5e6f7081", SsaidXml.read(out.toByteArray(), "10123"))
        }
    }

    @Test fun `a new file uses the requested format`() {
        assertTrue(SsaidXml.isBinary(put(null, "10123", "1a2b", "p", binaryWhenNew = true)!!))
    }

    @Test fun `ABX stays ABX with the same typed attributes`() {
        fun abx(target: List<Pair<String, String>>): ByteArray {
            val out = ByteArrayOutputStream()
            val s = BinaryXmlSerializer()
            s.setOutput(out, "UTF-8")
            s.startDocument(null, true)
            s.startTag(null, "settings")
            s.attributeInt(null, "version", -1)
            fun setting(attrs: List<Pair<String, String>>) {
                s.startTag(null, "setting")
                attrs.forEach { (k, v) ->
                    if (k == "defaultSysSet" || k == "preserve_in_restore") s.attributeBoolean(null, k, v == "true")
                    else s.attribute(null, k, v)
                }
                s.endTag(null, "setting")
            }
            setting(listOf("id" to "0", "name" to "userkey", "value" to userKey, "package" to "android",
                "defaultValue" to userKey, "defaultSysSet" to "true", "tag" to "null"))
            setting(target)
            s.endTag(null, "settings")
            s.startTag(null, "namespaceHashes")
            s.endTag(null, "namespaceHashes")
            s.endDocument()
            return out.toByteArray()
        }
        val before = abx(listOf("id" to "5", "name" to "10372", "value" to "0011223344556677", "package" to "pkg",
            "defaultValue" to "0011223344556677", "defaultSysSet" to "false", "tag" to "null"))
        val expected = abx(listOf("id" to "6", "name" to "10372", "value" to "8899aabbccddeeff", "package" to "pkg",
            "defaultValue" to "8899aabbccddeeff", "defaultSysSet" to "false", "tag" to "null"))

        val out = put(before, "10372", "8899aabbccddeeff", "pkg")!!

        assertTrue(SsaidXml.isBinary(out))
        assertArrayEquals(expected, out)
        assertEquals("8899aabbccddeeff", SsaidXml.read(out, "10372"))
    }

    @Test fun `a file that is not a complete settings document is not rewritten`() {
        val broken = listOf(
            systemText.substringBefore("</settings>"),
            systemText.replace("<settings version=\"-1\">", "<settings>"),
            "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<other version=\"-1\" />\n",
        )
        for (text in broken) {
            try {
                put(text.toByteArray(), "10372", "8899aabbccddeeff", "pkg")
                fail("expected a failure for: $text")
            } catch (_: Exception) {
            }
        }
    }
}
