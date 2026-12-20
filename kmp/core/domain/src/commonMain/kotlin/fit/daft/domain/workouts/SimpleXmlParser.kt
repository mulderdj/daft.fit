package fit.daft.domain.workouts

/** Exception thrown when [SimpleXmlParser] encounters malformed XML input. */
class XmlParseException(message: String) : IllegalArgumentException(message)

/** Pure-Kotlin XML element tree node with namespace prefixes stripped into [localName]. */
data class XmlNode(
    val rawName: String,
    val localName: String,
    val attributes: Map<String, String>,
    val children: List<XmlNode>,
    val text: String,
) {
    fun attr(name: String): String? = attributes[name]

    fun attrIgnoreCase(name: String): String? =
        attributes[name] ?: attributes.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    fun firstChild(localName: String): XmlNode? =
        children.firstOrNull { it.localName == localName }

    fun firstChildIgnoreCase(localName: String): XmlNode? =
        children.firstOrNull { it.localName.equals(localName, ignoreCase = true) }

    fun findAll(localName: String): List<XmlNode> {
        val out = ArrayList<XmlNode>()
        fun walk(node: XmlNode) {
            for (child in node.children) {
                if (child.localName == localName) out.add(child)
                walk(child)
            }
        }
        walk(this)
        return out
    }

    fun findFirst(localName: String): XmlNode? {
        for (child in children) {
            if (child.localName == localName) return child
            child.findFirst(localName)?.let { return it }
        }
        return null
    }
}

/**
 * Minimal pure-Kotlin XML parser supporting prologs, comments, CDATA,
 * self-closing tags, single/double-quoted attributes, namespace prefix
 * stripping, and numeric/named XML entities. Zero `javax.xml`/`java.io`.
 */
object SimpleXmlParser {
    fun parse(input: String): XmlNode {
        val cursor = Cursor(input)
        cursor.skipWhitespace()
        // Optional UTF-8 BOM
        if (!cursor.eof && cursor.peek() == '\uFEFF') cursor.pos++

        // Skip XML declaration, DOCTYPE, processing instructions, comments
        while (!cursor.eof) {
            cursor.skipWhitespace()
            when {
                cursor.startsWith("<?") -> cursor.skipUntil("?>", includeEnd = true)
                cursor.startsWith("<!--") -> cursor.skipUntil("-->", includeEnd = true)
                cursor.startsWith("<!DOCTYPE") -> cursor.skipDoctype()
                else -> break
            }
        }

        if (cursor.eof || cursor.peek() != '<') {
            throw XmlParseException("Expected root XML element")
        }
        val root = cursor.readElement()
        cursor.skipWhitespace()
        while (!cursor.eof) {
            when {
                cursor.startsWith("<!--") -> cursor.skipUntil("-->", includeEnd = true)
                cursor.startsWith("<?") -> cursor.skipUntil("?>", includeEnd = true)
                else -> break
            }
            cursor.skipWhitespace()
        }
        return root
    }

    fun decodeEntities(raw: String): String {
        if (!raw.contains('&')) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '&') {
                val semi = raw.indexOf(';', i + 1)
                if (semi > i + 1 && semi - i <= 12) {
                    val entity = raw.substring(i + 1, semi)
                    val decoded = when {
                        entity == "amp" -> "&"
                        entity == "lt" -> "<"
                        entity == "gt" -> ">"
                        entity == "quot" -> "\""
                        entity == "apos" -> "'"
                        entity.startsWith("#x") || entity.startsWith("#X") -> {
                            entity.substring(2).toIntOrNull(16)?.let { codePointToString(it) }
                        }
                        entity.startsWith("#") -> {
                            entity.substring(1).toIntOrNull(10)?.let { codePointToString(it) }
                        }
                        else -> null
                    }
                    if (decoded != null) {
                        out.append(decoded)
                        i = semi + 1
                        continue
                    }
                }
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun codePointToString(cp: Int): String =
        if (cp in 0..0xFFFF) {
            cp.toChar().toString()
        } else if (cp in 0x10000..0x10FFFF) {
            val u = cp - 0x10000
            charArrayOf((0xD800 + (u ushr 10)).toChar(), (0xDC00 + (u and 0x3FF)).toChar()).concatToString()
        } else {
            ""
        }

    private class Cursor(val s: String) {
        var pos: Int = 0
        val eof: Boolean get() = pos >= s.length

        fun peek(): Char = s[pos]
        fun startsWith(prefix: String): Boolean = s.startsWith(prefix, pos)

        fun skipWhitespace() {
            while (!eof && s[pos].isWhitespace()) pos++
        }

        fun skipUntil(token: String, includeEnd: Boolean) {
            val idx = s.indexOf(token, pos)
            if (idx < 0) throw XmlParseException("Unterminated XML construct expecting '$token'")
            pos = if (includeEnd) idx + token.length else idx
        }

        fun skipDoctype() {
            pos += "<!DOCTYPE".length
            var depth = 1
            while (!eof && depth > 0) {
                val c = s[pos++]
                if (c == '<') depth++
                else if (c == '>') depth--
            }
            if (depth != 0) throw XmlParseException("Unterminated DOCTYPE declaration")
        }

        fun readName(): String {
            val start = pos
            while (!eof) {
                val c = s[pos]
                if (c.isWhitespace() || c == '>' || c == '/' || c == '=') break
                pos++
            }
            if (pos == start) throw XmlParseException("Expected XML tag/attribute name at offset $pos")
            return s.substring(start, pos)
        }

        fun readAttrValue(): String {
            skipWhitespace()
            if (eof) throw XmlParseException("Unexpected EOF reading attribute value")
            val quote = s[pos]
            if (quote != '"' && quote != '\'') {
                throw XmlParseException("Expected quote for attribute value at offset $pos")
            }
            pos++
            val end = s.indexOf(quote, pos)
            if (end < 0) throw XmlParseException("Unterminated attribute value")
            val raw = s.substring(pos, end)
            pos = end + 1
            return decodeEntities(raw)
        }

        fun readElement(): XmlNode {
            if (eof || s[pos] != '<') throw XmlParseException("Expected '<' at offset $pos")
            pos++
            if (eof || s[pos] == '/' || s[pos] == '!' || s[pos] == '?') {
                throw XmlParseException("Invalid element start at offset $pos")
            }
            val rawName = readName()
            val localName = rawName.substringAfterLast(':')
            val attrs = LinkedHashMap<String, String>()

            while (true) {
                skipWhitespace()
                if (eof) throw XmlParseException("Unterminated start tag <$rawName>")
                if (startsWith("/>")) {
                    pos += 2
                    return XmlNode(rawName, localName, attrs, emptyList(), "")
                }
                if (peek() == '>') {
                    pos++
                    break
                }
                val attrName = readName()
                skipWhitespace()
                if (eof || peek() != '=') {
                    throw XmlParseException("Expected '=' after attribute '$attrName' in <$rawName>")
                }
                pos++
                attrs[attrName] = readAttrValue()
            }

            val children = ArrayList<XmlNode>()
            val textBuf = StringBuilder()

            while (!eof) {
                if (startsWith("</")) {
                    pos += 2
                    val closeName = readName()
                    skipWhitespace()
                    if (eof || peek() != '>') throw XmlParseException("Expected '>' closing </$closeName>")
                    pos++
                    if (closeName != rawName) {
                        throw XmlParseException("Mismatched closing tag </$closeName> for <$rawName>")
                    }
                    return XmlNode(rawName, localName, attrs, children, textBuf.toString())
                }
                when {
                    startsWith("<!--") -> skipUntil("-->", includeEnd = true)
                    startsWith("<![CDATA[") -> {
                        pos += "<![CDATA[".length
                        val end = s.indexOf("]]>", pos)
                        if (end < 0) throw XmlParseException("Unterminated CDATA section")
                        textBuf.append(s, pos, end)
                        pos = end + 3
                    }
                    startsWith("<?") -> skipUntil("?>", includeEnd = true)
                    peek() == '<' -> children.add(readElement())
                    else -> {
                        val nextLt = s.indexOf('<', pos)
                        val end = if (nextLt < 0) s.length else nextLt
                        textBuf.append(decodeEntities(s.substring(pos, end)))
                        pos = end
                    }
                }
            }
            throw XmlParseException("Unclosed element <$rawName>")
        }
    }
}
