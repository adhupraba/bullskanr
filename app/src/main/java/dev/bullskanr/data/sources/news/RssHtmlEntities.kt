package dev.bullskanr.data.sources.news

/**
 * Resolves common undeclared HTML named entities in RSS/Atom XML outside CDATA sections while
 * keeping XML predefined entities (`&amp;`, `&lt;`, `&gt;`, `&quot;`, `&apos;`) and numeric
 * character references intact, and decodes HTML/numeric entities in extracted text.
 */
internal object RssHtmlEntities {
    private const val CDATA_OPEN = "<![CDATA["
    private const val CDATA_CLOSE = "]]>"

    private val namedEntityRe = Regex("&([a-zA-Z][a-zA-Z0-9]+);")
    private val anyEntityRe = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]+);")
    private val xmlPredefinedEntities = setOf("amp", "lt", "gt", "quot", "apos")

    private val htmlEntities =
        mapOf(
            "nbsp" to '\u00A0',
            "ensp" to '\u2002',
            "emsp" to '\u2003',
            "thinsp" to '\u2009',
            "zwj" to '\u200D',
            "zwnj" to '\u200C',
            "ndash" to '\u2013',
            "mdash" to '\u2014',
            "lsquo" to '\u2018',
            "rsquo" to '\u2019',
            "sbquo" to '\u201A',
            "ldquo" to '\u201C',
            "rdquo" to '\u201D',
            "bdquo" to '\u201E',
            "lsaquo" to '\u2039',
            "rsaquo" to '\u203A',
            "laquo" to '\u00AB',
            "raquo" to '\u00BB',
            "hellip" to '\u2026',
            "bull" to '\u2022',
            "middot" to '\u00B7',
            "prime" to '\u2032',
            "Prime" to '\u2033',
            "minus" to '\u2212',
            "plusmn" to '\u00B1',
            "times" to '\u00D7',
            "divide" to '\u00F7',
            "deg" to '\u00B0',
            "permil" to '\u2030',
            "sect" to '\u00A7',
            "para" to '\u00B6',
            "dagger" to '\u2020',
            "Dagger" to '\u2021',
            "copy" to '\u00A9',
            "reg" to '\u00AE',
            "trade" to '\u2122',
            "euro" to '\u20AC',
            "pound" to '\u00A3',
            "yen" to '\u00A5',
            "cent" to '\u00A2',
            "frac12" to '\u00BD',
            "frac14" to '\u00BC',
            "frac34" to '\u00BE',
            "Agrave" to '\u00C0',
            "Aacute" to '\u00C1',
            "Acirc" to '\u00C2',
            "Atilde" to '\u00C3',
            "Auml" to '\u00C4',
            "Aring" to '\u00C5',
            "AElig" to '\u00C6',
            "Ccedil" to '\u00C7',
            "Egrave" to '\u00C8',
            "Eacute" to '\u00C9',
            "Ecirc" to '\u00CA',
            "Euml" to '\u00CB',
            "Igrave" to '\u00CC',
            "Iacute" to '\u00CD',
            "Icirc" to '\u00CE',
            "Iuml" to '\u00CF',
            "Ntilde" to '\u00D1',
            "Ograve" to '\u00D2',
            "Oacute" to '\u00D3',
            "Ocirc" to '\u00D4',
            "Otilde" to '\u00D5',
            "Ouml" to '\u00D6',
            "Oslash" to '\u00D8',
            "Ugrave" to '\u00D9',
            "Uacute" to '\u00DA',
            "Ucirc" to '\u00DB',
            "Uuml" to '\u00DC',
            "Yacute" to '\u00DD',
            "szlig" to '\u00DF',
            "agrave" to '\u00E0',
            "aacute" to '\u00E1',
            "acirc" to '\u00E2',
            "atilde" to '\u00E3',
            "auml" to '\u00E4',
            "aring" to '\u00E5',
            "aelig" to '\u00E6',
            "ccedil" to '\u00E7',
            "egrave" to '\u00E8',
            "eacute" to '\u00E9',
            "ecirc" to '\u00EA',
            "euml" to '\u00EB',
            "igrave" to '\u00EC',
            "iacute" to '\u00ED',
            "icirc" to '\u00EE',
            "iuml" to '\u00EF',
            "ntilde" to '\u00F1',
            "ograve" to '\u00F2',
            "oacute" to '\u00F3',
            "ocirc" to '\u00F4',
            "otilde" to '\u00F5',
            "ouml" to '\u00F6',
            "oslash" to '\u00F8',
            "ugrave" to '\u00F9',
            "uacute" to '\u00FA',
            "ucirc" to '\u00FB',
            "uuml" to '\u00FC',
            "yacute" to '\u00FD',
            "yuml" to '\u00FF',
        )

    /** Replaces known undeclared HTML entities outside `<![CDATA[...]]>` with numeric references. */
    fun replaceOutsideCdata(xml: String): String {
        val out = StringBuilder(xml.length)
        var pos = 0
        while (pos < xml.length) {
            val cdataStart = xml.indexOf(CDATA_OPEN, pos)
            if (cdataStart < 0) {
                out.append(replaceUndeclaredNamedEntities(xml.substring(pos)))
                break
            }
            if (cdataStart > pos) {
                out.append(replaceUndeclaredNamedEntities(xml.substring(pos, cdataStart)))
            }
            val cdataEnd = xml.indexOf(CDATA_CLOSE, cdataStart + CDATA_OPEN.length)
            if (cdataEnd < 0) {
                out.append(xml.substring(cdataStart))
                break
            }
            val after = cdataEnd + CDATA_CLOSE.length
            out.append(xml, cdataStart, after)
            pos = after
        }
        return out.toString()
    }

    /** Decodes XML, numeric, and common HTML entities in a single pass. */
    fun decodeAll(s: String): String =
        anyEntityRe.replace(s) { m ->
            val token = m.groupValues[1]
            when {
                token.startsWith("#x", ignoreCase = true) -> {
                    decodeCodePoint(token.substring(2), 16) ?: m.value
                }

                token.startsWith("#") -> {
                    decodeCodePoint(token.substring(1), 10) ?: m.value
                }

                token == "amp" -> {
                    "&"
                }

                token == "lt" -> {
                    "<"
                }

                token == "gt" -> {
                    ">"
                }

                token == "quot" -> {
                    "\""
                }

                token == "apos" -> {
                    "'"
                }

                token == "nbsp" -> {
                    " "
                }

                else -> {
                    (htmlEntities[token] ?: htmlEntities[token.lowercase()])?.toString() ?: m.value
                }
            }
        }

    private fun replaceUndeclaredNamedEntities(segment: String): String =
        namedEntityRe.replace(segment) { m ->
            val name = m.groupValues[1]
            if (name in xmlPredefinedEntities) {
                m.value
            } else {
                val resolved = htmlEntities[name] ?: htmlEntities[name.lowercase()]
                if (resolved != null) "&#${resolved.code};" else m.value
            }
        }

    private fun decodeCodePoint(
        raw: String,
        radix: Int,
    ): String? {
        val cp = raw.toIntOrNull(radix) ?: return null
        if (cp !in 1..Character.MAX_CODE_POINT || cp in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code) {
            return null
        }
        return String(Character.toChars(cp))
    }
}
