package tiiehenry.android.snapshot.provider.service.handler

import android.util.TypedXmlSerializer
import com.android.internal.util.BinaryXmlPullParser
import com.android.internal.util.BinaryXmlSerializer
import com.android.internal.util.FastXmlSerializer
import com.android.org.kxml2.io.KXmlParser
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlSerializer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64

/**
 * Reads and edits `settings_ssaid.xml` in the format system_server's `SettingsState` writes it.
 *
 * An edit keeps the file's format (ABX or text), the `version` of `<settings>`, every other
 * element and every attribute of other entries; only the target `<setting>` changes. The value
 * encoding follows that version: below 121 a null tag is the literal `"null"` and values are
 * never Base64, from 121 a null attribute is omitted and binary values go to `*Base64`.
 */
internal object SsaidXml {
    const val VERSION_NEW_ENCODING = 121

    private val ABX_MAGIC = byteArrayOf('A'.code.toByte(), 'B'.code.toByte(), 'X'.code.toByte(), 0)

    private const val TAG_SETTINGS = "settings"
    private const val TAG_SETTING = "setting"
    private const val ATTR_VERSION = "version"
    private const val ATTR_ID = "id"
    private const val ATTR_NAME = "name"
    private const val ATTR_VALUE = "value"
    private const val ATTR_VALUE_BASE64 = "valueBase64"
    private const val ATTR_PACKAGE = "package"
    private const val ATTR_DEFAULT_VALUE = "defaultValue"
    private const val ATTR_DEFAULT_VALUE_BASE64 = "defaultValueBase64"
    private const val ATTR_DEFAULT_SYS_SET = "defaultSysSet"
    private const val ATTR_TAG = "tag"
    private const val ATTR_PRESERVE_IN_RESTORE = "preserve_in_restore"
    private const val NULL_VALUE_OLD_STYLE = "null"

    /** ABX attributes system_server writes with a typed call; all others are strings. */
    private val INT_ATTRIBUTES = setOf(ATTR_VERSION)
    private val BOOLEAN_ATTRIBUTES = setOf(ATTR_DEFAULT_SYS_SET, ATTR_PRESERVE_IN_RESTORE)

    private sealed interface Node
    private class Start(val name: String, val attributes: MutableList<Pair<String, String>>) : Node
    private class End(val name: String) : Node
    private class Text(val text: String) : Node

    private class Document(val binary: Boolean, val nodes: MutableList<Node>) {
        val settings: Start = nodes.firstOrNull() as? Start
            ?: throw IOException("settings_ssaid.xml does not start with an element")
        val version: Int

        init {
            if (settings.name != TAG_SETTINGS) throw IOException("root element is ${settings.name}")
            version = settings.attr(ATTR_VERSION)?.toIntOrNull()
                ?: throw IOException("settings_ssaid.xml has no integer version")
        }

        val entries: List<Start>
            get() = nodes.filterIsInstance<Start>().filter { it.name == TAG_SETTING }
    }

    fun isBinary(bytes: ByteArray): Boolean =
        bytes.size >= ABX_MAGIC.size && ABX_MAGIC.indices.all { bytes[it] == ABX_MAGIC[it] }

    /** Null when [name] has no entry or its value is null. */
    fun read(bytes: ByteArray, name: String): String? {
        if (bytes.isEmpty()) return null
        val document = parse(bytes)
        val entry = document.entries.firstOrNull { it.attr(ATTR_NAME) == name } ?: return null
        return decodeValue(document.version, entry, ATTR_VALUE, ATTR_VALUE_BASE64)
    }

    /**
     * Sets [name] to [value] for [packageName], the way `insertSettingLocked(name, value, null,
     * true, packageName)` does: value and default become [value] and the entry gets the next id.
     * A missing or empty [original] starts a new file at [VERSION_NEW_ENCODING].
     *
     * @return the new file, or null when the entry already holds [value] for [packageName].
     */
    fun put(
        original: ByteArray?,
        name: String,
        value: String,
        packageName: String,
        binaryWhenNew: Boolean,
    ): ByteArray? {
        require(name.isNotEmpty() && !isBinaryText(name) && !isBinaryText(packageName)) {
            "invalid ssaid name or package"
        }
        val document = if (original == null || original.isEmpty()) {
            newDocument(binaryWhenNew)
        } else {
            parse(original)
        }
        val version = document.version
        require(version >= VERSION_NEW_ENCODING || !isBinaryText(value)) {
            "value cannot be stored at settings version $version"
        }
        val entries = document.entries
        val nextId = (entries.mapNotNull { it.attr(ATTR_ID)?.toLongOrNull() }.maxOrNull() ?: -1L) + 1
        val existing = entries.firstOrNull { it.attr(ATTR_NAME) == name }
        if (existing == null) {
            val endOfSettings = indexOfEnd(document)
            val attributes = mutableListOf(
                ATTR_ID to nextId.toString(),
                ATTR_NAME to name,
            )
            attributes += encodedValue(version, ATTR_VALUE, ATTR_VALUE_BASE64, value)
            attributes += ATTR_PACKAGE to packageName
            attributes += encodedValue(version, ATTR_DEFAULT_VALUE, ATTR_DEFAULT_VALUE_BASE64, value)
            attributes += ATTR_DEFAULT_SYS_SET to "false"
            if (version < VERSION_NEW_ENCODING) attributes += ATTR_TAG to NULL_VALUE_OLD_STYLE
            document.nodes.addAll(endOfSettings, listOf(Start(TAG_SETTING, attributes), End(TAG_SETTING)))
        } else {
            if (decodeValue(version, existing, ATTR_VALUE, ATTR_VALUE_BASE64) == value &&
                existing.attr(ATTR_PACKAGE) == packageName
            ) {
                return null
            }
            existing.set(ATTR_ID, nextId.toString())
            existing.replaceValue(version, ATTR_VALUE, ATTR_VALUE_BASE64, value)
            existing.set(ATTR_PACKAGE, packageName)
            val hadDefault = existing.has(ATTR_DEFAULT_VALUE) || existing.has(ATTR_DEFAULT_VALUE_BASE64)
            existing.replaceValue(version, ATTR_DEFAULT_VALUE, ATTR_DEFAULT_VALUE_BASE64, value)
            if (!hadDefault) {
                if (!existing.has(ATTR_DEFAULT_SYS_SET)) existing.set(ATTR_DEFAULT_SYS_SET, "false")
                if (!existing.has(ATTR_TAG) && version < VERSION_NEW_ENCODING) {
                    existing.set(ATTR_TAG, NULL_VALUE_OLD_STYLE)
                }
            }
        }
        return write(document)
    }

    private fun newDocument(binary: Boolean) = Document(
        binary,
        mutableListOf(
            Start(TAG_SETTINGS, mutableListOf(ATTR_VERSION to VERSION_NEW_ENCODING.toString())),
            End(TAG_SETTINGS),
        ),
    )

    private fun indexOfEnd(document: Document): Int {
        var depth = 0
        document.nodes.forEachIndexed { index, node ->
            when (node) {
                is Start -> depth++
                is End -> if (--depth == 0) return index
                is Text -> Unit
            }
        }
        throw IOException("settings element is not closed")
    }

    private fun parse(bytes: ByteArray): Document {
        val binary = isBinary(bytes)
        val parser: XmlPullParser = if (binary) BinaryXmlPullParser() else KXmlParser()
        parser.setInput(ByteArrayInputStream(bytes), Charsets.UTF_8.name())
        val nodes = mutableListOf<Node>()
        var depth = 0
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    depth++
                    nodes += Start(
                        parser.name,
                        MutableList(parser.attributeCount) {
                            parser.getAttributeName(it) to parser.getAttributeValue(it)
                        },
                    )
                }
                XmlPullParser.END_TAG -> {
                    depth--
                    nodes += End(parser.name)
                }
                // system_server writes no text; its serializer lays out the lines itself.
                XmlPullParser.TEXT -> if (depth > 0 && parser.text.isNotBlank()) nodes += Text(parser.text)
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        if (depth != 0) throw IOException("settings_ssaid.xml ends inside an element")
        return Document(binary, nodes)
    }

    private fun write(document: Document): ByteArray {
        val out = ByteArrayOutputStream()
        val serializer: XmlSerializer = if (document.binary) BinaryXmlSerializer() else FastXmlSerializer()
        serializer.setOutput(out, Charsets.UTF_8.name())
        serializer.startDocument(null, true)
        for (node in document.nodes) {
            when (node) {
                is Start -> {
                    serializer.startTag(null, node.name)
                    node.attributes.forEach { (name, value) -> attribute(serializer, document.binary, name, value) }
                }
                is End -> serializer.endTag(null, node.name)
                is Text -> serializer.text(node.text)
            }
        }
        serializer.endDocument()
        return out.toByteArray()
    }

    private fun attribute(serializer: XmlSerializer, binary: Boolean, name: String, value: String) {
        if (binary && serializer is TypedXmlSerializer) {
            if (name in INT_ATTRIBUTES) {
                value.toIntOrNull()?.let { serializer.attributeInt(null, name, it); return }
            }
            if (name in BOOLEAN_ATTRIBUTES && (value == "true" || value == "false")) {
                serializer.attributeBoolean(null, name, value == "true")
                return
            }
        }
        serializer.attribute(null, name, value)
    }

    private fun decodeValue(version: Int, entry: Start, attr: String, base64Attr: String): String? {
        if (version >= VERSION_NEW_ENCODING) {
            entry.attr(attr)?.let { return it }
            return entry.attr(base64Attr)?.let(::base64Decode)
        }
        return entry.attr(attr)?.takeUnless { it == NULL_VALUE_OLD_STYLE }
    }

    private fun encodedValue(version: Int, attr: String, base64Attr: String, value: String): Pair<String, String> =
        if (version >= VERSION_NEW_ENCODING && isBinaryText(value)) base64Attr to base64Encode(value) else attr to value

    private fun Start.attr(name: String): String? = attributes.firstOrNull { it.first == name }?.second

    private fun Start.has(name: String): Boolean = attributes.any { it.first == name }

    private fun Start.set(name: String, value: String) {
        val index = attributes.indexOfFirst { it.first == name }
        if (index >= 0) attributes[index] = name to value else attributes += name to value
    }

    /** Writes [value] at the position of whichever of the two attributes was there. */
    private fun Start.replaceValue(version: Int, attr: String, base64Attr: String, value: String) {
        val encoded = encodedValue(version, attr, base64Attr, value)
        val index = attributes.indexOfFirst { it.first == attr || it.first == base64Attr }
        attributes.removeAll { it.first == attr || it.first == base64Attr }
        if (index >= 0) attributes.add(index, encoded) else attributes += encoded
    }

    /** `SettingsState.isBinary`: characters KXmlSerializer cannot write. */
    private fun isBinaryText(s: String): Boolean = s.any { c ->
        !((c in '\u0020'..'\ud7ff') || (c in '\ue000'..'\ufffd'))
    }

    private fun base64Encode(s: String): String {
        val bytes = ByteArray(s.length * 2)
        s.forEachIndexed { i, ch ->
            bytes[i * 2] = (ch.code shr 8).toByte()
            bytes[i * 2 + 1] = ch.code.toByte()
        }
        return Base64.getEncoder().encodeToString(bytes)
    }

    private fun base64Decode(s: String): String {
        val bytes = Base64.getMimeDecoder().decode(s)
        val sb = StringBuilder(bytes.size / 2)
        var i = 0
        while (i < bytes.size - 1) {
            sb.append(((bytes[i].toInt() and 0xff) shl 8 or (bytes[i + 1].toInt() and 0xff)).toChar())
            i += 2
        }
        return sb.toString()
    }
}
