// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.toolkit

import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import java.io.ByteArrayOutputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Element

private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

/** Only modify the three declared WFF/API fields. Never change package identity or permissions. */
object ManifestProfiles {
    fun adapt(original: ByteArray, wff: Int): ByteArray {
        require(wff in 2..5)
        require(original.size in 1..(256 * 1024))
        val sdk = wff + 32
        val input = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(original)).toString().removePrefix("\uFEFF")
        require('\u0000' !in input && "<!DOCTYPE" !in input && "<!ENTITY" !in input) {
            "DTD/entity declarations are forbidden"
        }
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        f.setExpandEntityReferences(false)
        // Android parser may not implement JAXP 1.5 attributes; DTD is rejected above.
        runCatching { f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
        runCatching { f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
        val builder = f.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw SAXException("External entities forbidden") }
        val doc = builder.parse(InputSource(StringReader(input)))
        require(doc.documentElement.tagName == "manifest")
        require(doc.getElementsByTagName("uses-permission").length == 0) {
            "A face APK may not request permissions"
        }
        val app = doc.getElementsByTagName("application")
        require(app.length == 1)
        val application = app.item(0) as Element
        require(application.getAttributeNS(ANDROID_NS, "hasCode") == "false")
        val sdkNodes = doc.getElementsByTagName("uses-sdk")
        require(sdkNodes.length == 1)
        val sdkNode = sdkNodes.item(0) as Element
        sdkNode.setAttributeNS(ANDROID_NS, "android:minSdkVersion", sdk.toString())
        sdkNode.setAttributeNS(ANDROID_NS, "android:targetSdkVersion", sdk.toString())
        val fields = doc.getElementsByTagName("property")
        val marker = (0 until fields.length).map { fields.item(it) as Element }.filter {
            it.getAttributeNS(ANDROID_NS, "name") == "com.google.wear.watchface.format.version"
        }
        require(marker.size == 1 && marker.single().parentNode == application)
        marker.single().setAttributeNS(ANDROID_NS, "android:value", wff.toString())

        val t = TransformerFactory.newInstance()
        runCatching { t.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
        runCatching { t.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "") }
        val transformer = t.newTransformer()
        transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
        return ByteArrayOutputStream().use { out ->
            transformer.transform(DOMSource(doc), StreamResult(out))
            out.toByteArray()
        }
    }
}
