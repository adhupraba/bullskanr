package dev.bullskanr.data.sources.news

import dev.bullskanr.domain.runCatchingCancellable
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.nio.charset.Charset
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory

internal data class ParsedFeedItem(
    val fields: Map<String, String>,
    val linkHref: String?,
)

/**
 * Resilient RSS/Atom XML reader that respects declared byte encodings (e.g. `ISO-8859-1`), resolves
 * common undeclared HTML entities outside CDATA, and isolates malformed `<item>`/`<entry>` blocks.
 */
internal object RssXml {
    private const val XML_HEADER_SCAN_BYTES = 512
    private const val UTF8_BOM_LEN = 3
    private const val UTF16_BOM_LEN = 2
    private const val UTF32_BOM_LEN = 4
    private const val CDATA_OPEN = "<![CDATA["
    private const val CDATA_CLOSE = "]]>"
    private const val COMMENT_OPEN = "<!--"
    private const val COMMENT_CLOSE = "-->"
    private const val FIELD_DEPTH = 3

    private val xmlEncodingRe =
        Regex("""^\s*<\?xml\b[^>]*\bencoding\s*=\s*["']([A-Za-z0-9._:-]+)["']""", RegexOption.IGNORE_CASE)
    private val htmlTagRe = Regex("</?[a-zA-Z][^>]*>|<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val whitespaceRe = Regex("\\s+")

    fun parseItems(bytes: ByteArray): List<ParsedFeedItem> = parseItems(decodeXmlBytes(bytes))

    fun parseItems(xml: String): List<ParsedFeedItem> {
        if (xml.isBlank()) return emptyList()
        val sanitized = RssHtmlEntities.replaceOutsideCdata(stripIllegalXmlChars(xml))
        val chunks = extractItemChunks(sanitized)
        if (chunks.isEmpty()) return emptyList()
        val factory = newSaxFactory()
        return chunks.mapNotNull { chunk ->
            runCatchingCancellable { parseSingleItem(chunk, factory) }.getOrNull()
        }
    }

    fun cleanHtml(s: String): String {
        if (s.isBlank()) return ""
        val withoutTags = htmlTagRe.replace(s, " ")
        val decoded = RssHtmlEntities.decodeAll(withoutTags)
        return whitespaceRe.replace(decoded.replace('\u00A0', ' '), " ").trim()
    }

    internal fun decodeXmlBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        return when {
            bytes.size >= UTF8_BOM_LEN &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte() -> {
                String(bytes, UTF8_BOM_LEN, bytes.size - UTF8_BOM_LEN, Charsets.UTF_8)
            }

            bytes.size >= UTF32_BOM_LEN &&
                bytes[0] == 0x00.toByte() &&
                bytes[1] == 0x00.toByte() &&
                bytes[2] == 0xFE.toByte() &&
                bytes[3] == 0xFF.toByte() -> {
                String(bytes, UTF32_BOM_LEN, bytes.size - UTF32_BOM_LEN, Charset.forName("UTF-32BE"))
            }

            bytes.size >= UTF32_BOM_LEN &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xFE.toByte() &&
                bytes[2] == 0x00.toByte() &&
                bytes[3] == 0x00.toByte() -> {
                String(bytes, UTF32_BOM_LEN, bytes.size - UTF32_BOM_LEN, Charset.forName("UTF-32LE"))
            }

            bytes.size >= UTF16_BOM_LEN &&
                bytes[0] == 0xFE.toByte() &&
                bytes[1] == 0xFF.toByte() -> {
                String(bytes, UTF16_BOM_LEN, bytes.size - UTF16_BOM_LEN, Charsets.UTF_16BE)
            }

            bytes.size >= UTF16_BOM_LEN &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xFE.toByte() -> {
                String(bytes, UTF16_BOM_LEN, bytes.size - UTF16_BOM_LEN, Charsets.UTF_16LE)
            }

            else -> {
                val head = String(bytes, 0, minOf(bytes.size, XML_HEADER_SCAN_BYTES), Charsets.ISO_8859_1)
                val declared = xmlEncodingRe.find(head)?.groupValues?.get(1)
                val charset =
                    declared?.let { name ->
                        runCatching { Charset.forName(name) }.getOrNull()
                    } ?: Charsets.UTF_8
                String(bytes, charset)
            }
        }
    }

    private fun stripIllegalXmlChars(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            val valid = ch == '\t' || ch == '\n' || ch == '\r' || ch.code in 0x20..0xD7FF || ch.code in 0xE000..0xFFFD
            if (valid) sb.append(ch)
        }
        return sb.toString()
    }

    private fun extractItemChunks(xml: String): List<String> {
        val chunks = mutableListOf<String>()
        var i = 0
        while (i < xml.length) {
            val specialEnd = skipSpecialSection(xml, i)
            if (specialEnd > i) {
                i = specialEnd
                continue
            }
            val tagName =
                when {
                    startsOpenTag(xml, i, "item") -> "item"
                    startsOpenTag(xml, i, "entry") -> "entry"
                    else -> null
                }
            if (tagName == null) {
                i++
                continue
            }
            val openEnd = findTagEnd(xml, i)
            if (openEnd < 0) break
            if (openEnd > i && xml[openEnd - 1] == '/') {
                i = openEnd + 1
                continue
            }
            var j = openEnd + 1
            var matchedEnd = -1
            var interruptedAt = -1
            while (j < xml.length) {
                val innerSpecialEnd = skipSpecialSection(xml, j)
                if (innerSpecialEnd > j) {
                    j = innerSpecialEnd
                    continue
                }
                if (startsOpenTag(xml, j, "item") || startsOpenTag(xml, j, "entry")) {
                    interruptedAt = j
                    break
                }
                if (startsCloseTag(xml, j, tagName)) {
                    val closeEnd = xml.indexOf('>', j + 2 + tagName.length)
                    if (closeEnd >= 0) {
                        matchedEnd = closeEnd + 1
                    }
                    break
                }
                j++
            }
            if (matchedEnd > i) {
                chunks += xml.substring(i, matchedEnd)
                i = matchedEnd
            } else if (interruptedAt > i) {
                // Previous <item>/<entry> was unclosed; restart cleanly at the next item.
                i = interruptedAt
            } else {
                break
            }
        }
        return chunks
    }

    private fun skipSpecialSection(
        xml: String,
        pos: Int,
    ): Int =
        when {
            xml.startsWith(CDATA_OPEN, pos) -> {
                val end = xml.indexOf(CDATA_CLOSE, pos + CDATA_OPEN.length)
                if (end < 0) xml.length else end + CDATA_CLOSE.length
            }

            xml.startsWith(COMMENT_OPEN, pos) -> {
                val end = xml.indexOf(COMMENT_CLOSE, pos + COMMENT_OPEN.length)
                if (end < 0) xml.length else end + COMMENT_CLOSE.length
            }

            else -> {
                pos
            }
        }

    private fun startsOpenTag(
        xml: String,
        pos: Int,
        tagName: String,
    ): Boolean {
        if (!xml.startsWith("<$tagName", pos)) return false
        val nextIdx = pos + 1 + tagName.length
        if (nextIdx >= xml.length) return false
        val ch = xml[nextIdx]
        return ch == '>' || ch == '/' || ch.isWhitespace()
    }

    private fun startsCloseTag(
        xml: String,
        pos: Int,
        tagName: String,
    ): Boolean {
        if (!xml.startsWith("</$tagName", pos)) return false
        var idx = pos + 2 + tagName.length
        while (idx < xml.length && xml[idx].isWhitespace()) idx++
        return idx < xml.length && xml[idx] == '>'
    }

    private fun findTagEnd(
        xml: String,
        pos: Int,
    ): Int {
        var i = pos + 1
        var quote: Char? = null
        while (i < xml.length) {
            val ch = xml[i]
            if (quote != null) {
                if (ch == quote) quote = null
            } else {
                when (ch) {
                    '"', '\'' -> quote = ch
                    '>' -> return i
                }
            }
            i++
        }
        return -1
    }

    private fun newSaxFactory(): SAXParserFactory =
        SAXParserFactory.newInstance().apply {
            isNamespaceAware = false
            isValidating = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        }

    private fun parseSingleItem(
        chunk: String,
        factory: SAXParserFactory,
    ): ParsedFeedItem {
        val fields = HashMap<String, StringBuilder>()
        var linkHref: String? = null
        var depth = 0
        var currentField: String? = null
        val handler =
            object : DefaultHandler() {
                override fun resolveEntity(
                    publicId: String?,
                    systemId: String?,
                ): InputSource = InputSource(StringReader(""))

                override fun startElement(
                    uri: String?,
                    localName: String?,
                    qName: String?,
                    attributes: Attributes?,
                ) {
                    depth++
                    if (depth == FIELD_DEPTH) {
                        val tag = qName?.ifEmpty { null } ?: localName.orEmpty()
                        currentField = tag
                        if (tag == "link" && attributes != null) {
                            val href = attributes.getValue("href")?.trim()?.takeIf { it.isNotEmpty() }
                            val rel = attributes.getValue("rel")?.trim()
                            if (href != null && (linkHref == null || rel.isNullOrEmpty() || rel.equals("alternate", ignoreCase = true))) {
                                linkHref = href
                            }
                        }
                    }
                }

                override fun characters(
                    ch: CharArray?,
                    start: Int,
                    length: Int,
                ) {
                    if (depth >= FIELD_DEPTH && ch != null) {
                        currentField?.let { key ->
                            fields.getOrPut(key) { StringBuilder() }.append(ch, start, length)
                        }
                    }
                }

                override fun endElement(
                    uri: String?,
                    localName: String?,
                    qName: String?,
                ) {
                    if (depth == FIELD_DEPTH) {
                        currentField = null
                    }
                    depth--
                }
            }
        factory.newSAXParser().parse(InputSource(StringReader("<feed>$chunk</feed>")), handler)
        return ParsedFeedItem(fields.mapValues { it.value.toString() }, linkHref)
    }
}
