// A small XML tree for Syncthing's config.xml: elements, attributes, text and comments, written back in their order.

class XmlText(val text: String)

/** A comment, a processing instruction or a doctype, kept as it was read. */
class XmlRaw(val raw: String)

class XmlElement(val name: String) {
    val attributes = LinkedHashMap<String, String>()

    /** [XmlElement], [XmlText] and [XmlRaw] nodes. */
    val children = ArrayList<Any>()

    fun elements(name: String): List<XmlElement> = children.filter { it is XmlElement && it.name == name }.map { it as XmlElement }

    fun child(name: String): XmlElement? = elements(name).firstOrNull()

    /** The text of this element and every element in it. */
    fun text(): String {
        val out = StringBuilder()
        for (c in children) {
            when (c) {
                is XmlText -> out.append(c.text)
                is XmlElement -> out.append(c.text())
            }
        }
        return out.toString()
    }

    fun childOrNew(name: String): XmlElement = child(name) ?: XmlElement(name).also { children.add(it) }

    fun set(name: String, value: String) = setList(name, listOf(value))

    /** Replaces every child named [name] with one per value, where the first of them was. */
    fun setList(name: String, values: List<String>) {
        val at = children.indexOfFirst { it is XmlElement && it.name == name }
        children.removeAll { it is XmlElement && it.name == name }
        val fresh = values.map { v -> XmlElement(name).also { it.children.add(XmlText(v)) } }
        if (at < 0) children.addAll(fresh) else children.addAll(minOf(at, children.size), fresh)
    }
}

class XmlDocument(val before: List<Any>, val root: XmlElement, val after: List<Any>)

class XmlError(message: String) : Exception(message)

object Xml {
    fun parse(source: String): XmlDocument = Parser(source.removePrefix("\uFEFF")).document()

    fun write(doc: XmlDocument): String {
        val out = StringBuilder()
        for (n in doc.before) node(out, n)
        node(out, doc.root)
        for (n in doc.after) node(out, n)
        return out.toString()
    }

    private fun node(out: StringBuilder, n: Any) {
        when (n) {
            is XmlRaw -> out.append(n.raw)
            is XmlText -> out.append(escape(n.text, attribute = false))
            is XmlElement -> {
                out.append('<').append(n.name)
                for ((k, v) in n.attributes) out.append(' ').append(k).append("=\"").append(escape(v, attribute = true)).append('"')
                out.append('>')
                for (c in n.children) node(out, c)
                out.append("</").append(n.name).append('>')
            }
        }
    }

    private fun escape(s: String, attribute: Boolean): String {
        if (s.none { it == '&' || it == '<' || it == '>' || attribute && (it == '"' || it == '\n' || it == '\r' || it == '\t') }) return s
        val out = StringBuilder()
        for (c in s) {
            when {
                c == '&' -> out.append("&amp;")
                c == '<' -> out.append("&lt;")
                c == '>' -> out.append("&gt;")
                attribute && c == '"' -> out.append("&quot;")
                attribute && c == '\n' -> out.append("&#xA;")
                attribute && c == '\r' -> out.append("&#xD;")
                attribute && c == '\t' -> out.append("&#x9;")
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    private class Parser(val s: String) {
        var i = 0

        fun document(): XmlDocument {
            val before = ArrayList<Any>()
            while (true) {
                val text = textUntilTag()
                if (text.isNotEmpty()) {
                    if (text.isNotBlank()) throw XmlError("text before the root element")
                    before.add(XmlRaw(text))
                }
                if (i >= s.length) throw XmlError("no root element")
                val misc = misc() ?: break
                before.add(misc)
            }
            val root = element()
            val after = ArrayList<Any>()
            while (i < s.length) {
                val text = textUntilTag()
                if (text.isNotEmpty()) {
                    if (text.isNotBlank()) throw XmlError("text after the root element")
                    after.add(XmlRaw(text))
                }
                if (i >= s.length) break
                after.add(misc() ?: throw XmlError("a second root element"))
            }
            return XmlDocument(before, root, after)
        }

        /** A comment, processing instruction or doctype at [i], or null when an element starts there. */
        fun misc(): XmlRaw? = when {
            s.startsWith("<?", i) -> XmlRaw(until("?>"))
            s.startsWith("<!--", i) -> XmlRaw(until("-->"))
            s.startsWith("<!DOCTYPE", i) -> {
                val end = s.indexOf('>', i)
                if (end < 0 || s.substring(i, end).contains('[')) throw XmlError("an unsupported doctype")
                XmlRaw(s.substring(i, end + 1)).also { i = end + 1 }
            }
            else -> null
        }

        fun until(end: String): String {
            val at = s.indexOf(end, i)
            if (at < 0) throw XmlError("'$end' is missing")
            val raw = s.substring(i, at + end.length)
            i = at + end.length
            return raw
        }

        fun textUntilTag(): String {
            val at = s.indexOf('<', i).let { if (it < 0) s.length else it }
            val raw = s.substring(i, at)
            i = at
            return raw
        }

        fun name(): String {
            val start = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] in NAME_CHARS)) i++
            if (i == start) throw XmlError("a name is missing at $start")
            return s.substring(start, i)
        }

        fun spaces() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun expect(c: Char) {
            if (i >= s.length || s[i] != c) throw XmlError("'$c' is missing at $i")
            i++
        }

        fun element(): XmlElement {
            expect('<')
            val e = XmlElement(name())
            while (true) {
                spaces()
                if (i >= s.length) throw XmlError("<${e.name}> is not closed")
                if (s.startsWith("/>", i)) {
                    i += 2
                    return e
                }
                if (s[i] == '>') {
                    i++
                    break
                }
                val key = name()
                spaces()
                expect('=')
                spaces()
                val quote = s.getOrNull(i) ?: throw XmlError("an attribute value is missing")
                if (quote != '"' && quote != '\'') throw XmlError("an attribute value is not quoted at $i")
                val end = s.indexOf(quote, i + 1)
                if (end < 0) throw XmlError("an attribute value is not closed")
                e.attributes[key] = decode(s.substring(i + 1, end))
                i = end + 1
            }
            while (true) {
                if (i >= s.length) throw XmlError("<${e.name}> is not closed")
                val text = textUntilTag()
                if (text.isNotEmpty()) e.children.add(XmlText(decode(text)))
                if (i >= s.length) throw XmlError("<${e.name}> is not closed")
                when {
                    s.startsWith("</", i) -> {
                        i += 2
                        val closing = name()
                        if (closing != e.name) throw XmlError("</$closing> closes <${e.name}>")
                        spaces()
                        expect('>')
                        return e
                    }
                    s.startsWith("<![CDATA[", i) -> {
                        val raw = until("]]>")
                        e.children.add(XmlText(raw.substring(9, raw.length - 3)))
                    }
                    else -> e.children.add(misc() ?: element())
                }
            }
        }

        fun decode(raw: String): String {
            if ('&' !in raw) return raw
            val out = StringBuilder()
            var j = 0
            while (j < raw.length) {
                val c = raw[j]
                if (c != '&') {
                    out.append(c)
                    j++
                    continue
                }
                val end = raw.indexOf(';', j)
                if (end < 0) throw XmlError("an entity is not closed")
                val entity = raw.substring(j + 1, end)
                out.append(
                    when {
                        entity == "amp" -> "&"
                        entity == "lt" -> "<"
                        entity == "gt" -> ">"
                        entity == "quot" -> "\""
                        entity == "apos" -> "'"
                        entity.startsWith("#x") -> code(entity.substring(2).toIntOrNull(16), entity)
                        entity.startsWith("#") -> code(entity.substring(1).toIntOrNull(), entity)
                        else -> throw XmlError("the entity &$entity; is unknown")
                    },
                )
                j = end + 1
            }
            return out.toString()
        }

        fun code(value: Int?, entity: String): String {
            if (value == null || value < 0 || value > 0x10FFFF) throw XmlError("the entity &$entity; is not a character")
            if (value < 0x10000) return value.toChar().toString()
            val v = value - 0x10000
            return charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
        }
    }

    private const val NAME_CHARS = "_-.:"
}
