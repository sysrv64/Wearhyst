/* SPDX-License-Identifier: Apache-2.0 */
package studio.sysrv.fastwwf

import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.SAXParserFactory
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

internal fun Element.children(): List<Element> {
    val result = ArrayList<Element>()
    var n = firstChild
    while (n != null) {
        if (n is Element) result += n
        n = n.nextSibling
    }
    return result
}

internal fun Element.children(tag: String): List<Element> = children().filter { it.tagName == tag }

internal fun Element.up(): Element? = parentNode as? Element

internal fun Element.ancestors(): Sequence<Element> = generateSequence(this as Element?) { it.up() }

internal fun Element.descendants(): List<Element> {
    val list = ArrayList<Element>()
    val queue = ArrayDeque<Element>()
    queue.addLast(this)
    while (queue.isNotEmpty()) {
        val e = queue.removeLast()
        list += e
        for (child in e.children().asReversed()) queue.addLast(child)
    }
    return list
}

internal fun Element.attr(name: String): String? =
    if (hasAttribute(name)) getAttribute(name) else null

internal fun Element.location(): String {
    val nodes = ancestors().take(20).toList().asReversed()
    return nodes.joinToString("/") { n ->
        n.tagName + (n.attr("name") ?: n.attr("id") ?: n.attr("slotId"))?.let { "[$it]" }.orEmpty()
    }
}

internal fun Document.new(tag: String, vararg attrs: Pair<String, String>): Element =
    createElement(tag).also { e -> attrs.forEach { (k, v) -> e.setAttribute(k, v) } }

internal fun Element.append(tag: String, vararg attrs: Pair<String, String>): Element =
    ownerDocument.new(tag, *attrs).also { appendChild(it) }

internal fun digest(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        "%02x".format(java.util.Locale.ROOT, it.toInt() and 255)
    }

internal object SecureXml {
    fun parse(bytes: ByteArray, s: Session): Document {
        if (bytes.size > s.options.maxInputBytes)
            s.fail("INPUT_LIMIT", "XML exceeds ${s.options.maxInputBytes} bytes")
        val source =
            try {
                StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
                    .removePrefix("\uFEFF")
            } catch (e: Exception) {
                s.fail("INVALID_UTF8", "Input must be well-formed UTF-8 XML")
            }
        // Explicit UTF-8-only contract plus rejection of DTD/entity declarations
        // before parser creation, independent of JAXP provider feature support.
        if (
            source.indexOf('\u0000') >= 0 ||
                Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(source)
        )
            s.fail("UNSAFE_XML", "DTD and entity declarations are forbidden")
        // Count structure without allocating a DOM. Post-parse limits alone
        // cannot protect a low-memory Android host from a tiny repeated-tag
        // document that expands into millions of Java DOM objects.
        preflightStructure(source, s)
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        fun feature(key: String, value: Boolean) {
            try {
                f.setFeature(key, value)
            } catch (_: Exception) {
                /* preflight + resolver enforce denial */
            }
        }
        feature("http://apache.org/xml/features/disallow-doctype-decl", true)
        feature("http://xml.org/sax/features/external-general-entities", false)
        feature("http://xml.org/sax/features/external-parameter-entities", false)
        feature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        feature("http://javax.xml.XMLConstants/feature/secure-processing", true)
        try {
            f.setXIncludeAware(false)
        } catch (_: Exception) {}
        f.isExpandEntityReferences = false
        try {
            f.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "")
        } catch (_: Exception) {}
        try {
            f.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "")
        } catch (_: Exception) {}
        val b = f.newDocumentBuilder()
        b.setEntityResolver { _, _ -> throw SAXException("External entities forbidden") }
        b.setErrorHandler(
            object : DefaultHandler() {
                override fun error(e: SAXParseException) {
                    throw e
                }

                override fun fatalError(e: SAXParseException) {
                    throw e
                }
            }
        )
        val doc =
            try {
                b.parse(InputSource(StringReader(source)))
            } catch (e: Exception) {
                s.fail(
                    "XML_PARSE",
                    "Malformed XML: ${e.message?.take(300) ?: e.javaClass.simpleName}",
                )
            }
        if (doc.doctype != null) s.fail("UNSAFE_XML", "DTD not permitted")
        if (
            doc.documentElement?.tagName != "WatchFace" ||
                !doc.documentElement.namespaceURI.isNullOrEmpty()
        )
            s.fail("ROOT", "Expected an unnamespaced WatchFace root")
        // Iterative bound, prevents recursion and adversarial expansion.
        checkBounds(doc, s)
        return doc
    }

    private fun preflightStructure(source: String, s: Session) {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        fun feature(key: String, value: Boolean) {
            try {
                factory.setFeature(key, value)
            } catch (_: Exception) {}
        }
        feature("http://apache.org/xml/features/disallow-doctype-decl", true)
        feature("http://xml.org/sax/features/external-general-entities", false)
        feature("http://xml.org/sax/features/external-parameter-entities", false)
        feature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        feature("http://javax.xml.XMLConstants/feature/secure-processing", true)
        try {
            factory.setXIncludeAware(false)
        } catch (_: Exception) {}
        val reader = factory.newSAXParser().xmlReader
        reader.entityResolver =
            org.xml.sax.EntityResolver { _, _ -> throw SAXException("External entities forbidden") }
        var depth = 0
        var elements = 0
        val handler =
            object : DefaultHandler() {
                override fun startElement(
                    uri: String?,
                    localName: String?,
                    qName: String?,
                    attributes: Attributes?,
                ) {
                    depth++
                    elements++
                    if (depth > s.options.maxDepth)
                        s.fail(
                            "DEPTH_LIMIT",
                            "XML nesting exceeds ${s.options.maxDepth} before DOM parse",
                        )
                    if (elements > s.options.maxNodes)
                        s.fail(
                            "NODE_LIMIT",
                            "XML exceeds ${s.options.maxNodes} elements before DOM parse",
                        )
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    depth--
                }

                override fun error(e: SAXParseException) {
                    throw e
                }

                override fun fatalError(e: SAXParseException) {
                    throw e
                }
            }
        reader.contentHandler = handler
        reader.errorHandler = handler
        try {
            reader.parse(InputSource(StringReader(source)))
        } catch (e: LoweringFailure) {
            throw e
        } catch (e: Exception) {
            s.fail("XML_PARSE", "Malformed XML: ${e.message?.take(300)?:e.javaClass.simpleName}")
        }
    }

    fun checkBounds(doc: Document, s: Session) {
        val stack = ArrayDeque<Pair<Node, Int>>()
        stack.add(doc to 0)
        var nodes = 0
        while (stack.isNotEmpty()) {
            val (n, depth) = stack.removeLast()
            nodes++
            if (nodes > s.options.maxNodes)
                s.fail("NODE_LIMIT", "XML exceeds ${s.options.maxNodes} DOM nodes")
            if (depth > s.options.maxDepth)
                s.fail("DEPTH_LIMIT", "XML nesting exceeds ${s.options.maxDepth}")
            if (
                n.nodeType == Node.ENTITY_REFERENCE_NODE ||
                    n.nodeType == Node.DOCUMENT_TYPE_NODE ||
                    n.nodeType == Node.PROCESSING_INSTRUCTION_NODE
            )
                s.fail("UNSAFE_XML", "External or processing XML declarations are unsupported")
            if (n is Element && (!n.namespaceURI.isNullOrEmpty() || n.tagName.contains(':')))
                s.fail("NAMESPACE", "WFF must use unnamespaced elements", n.location())
            var c = n.lastChild
            while (c != null) {
                stack.add(c to depth + 1)
                c = c.previousSibling
            }
        }
    }

    /** Compact, deterministic, attribute-order canonical serializer. */
    fun serialize(doc: Document, s: Session): ByteArray {
        val buf = ByteArrayOutputStream()
        fun push(t: String) {
            val bytes = t.toByteArray(StandardCharsets.UTF_8)
            if (buf.size().toLong() + bytes.size > s.options.maxOutputBytes)
                s.fail("OUTPUT_LIMIT", "Lowered XML exceeds ${s.options.maxOutputBytes} bytes")
            buf.write(bytes)
        }
        fun esc(t: String, attr: Boolean): String =
            buildString(t.length) {
                for (c in t) when (c) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> if (attr) append("&quot;") else append(c)
                    '\r' -> append("&#13;")
                    '\n' -> if (attr) append("&#10;") else append(c)
                    '\t' -> if (attr) append("&#9;") else append(c)
                    else -> append(c)
                }
            }
        fun write(e: Element) {
            push("<" + e.tagName)
            val attrs =
                (0 until e.attributes.length).map { e.attributes.item(it) }.sortedBy { it.nodeName }
            for (a in attrs) push(" " + a.nodeName + "=\"" + esc(a.nodeValue, true) + "\"")
            val children = e.children()
            // Mixed content tags are not reformatted. On structural parents,
            // indentation-only text is nonsemantic when children are elements.
            val preserve =
                e.tagName in
                    setOf(
                        "Font",
                        "BitmapFont",
                        "Template",
                        "Text",
                        "TextCircular",
                        "Upper",
                        "Lower",
                        "Expression",
                    )
            val content = ArrayList<Node>()
            var n = e.firstChild
            while (n != null) {
                if (
                    n is Element ||
                        ((n.nodeType == Node.TEXT_NODE || n.nodeType == Node.CDATA_SECTION_NODE) &&
                            (preserve || children.isEmpty() || !n.nodeValue.isNullOrBlank()))
                )
                    content += n
                n = n.nextSibling
            }
            if (content.isEmpty()) {
                push("/>")
                return
            }
            push(">")
            for (item in content) if (item is Element) write(item)
            else push(esc(item.nodeValue ?: "", false))
            push("</" + e.tagName + ">")
        }
        push("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        write(doc.documentElement)
        push("\n")
        return buf.toByteArray()
    }
}
