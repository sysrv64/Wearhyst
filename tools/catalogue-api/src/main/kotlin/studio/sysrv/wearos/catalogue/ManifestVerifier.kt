// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.catalogue

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

private const val ANDROID="http://schemas.android.com/apk/res/android"
internal fun checkedXml(bytes: ByteArray): String {
    val text=utf8(bytes)
    if(text.contains("<!DOCTYPE",ignoreCase=true) || text.contains("<!ENTITY",ignoreCase=true) || '\u0000' in text) invalid("DTD/entities or NUL forbidden in resource XML")
    return text
}

private fun parseXml(bytes: ByteArray, handler: DefaultHandler) {
    val text=checkedXml(bytes)
    try {
        val factory=SAXParserFactory.newInstance()
        factory.isNamespaceAware=true
        factory.isValidating=false
        // Different Android and desktop SAX implementations expose different
        // features. No DTD/entity markup is accepted above; also configure
        // every supported feature and hard-fail external entity resolution.
        for(feature in listOf("http://xml.org/sax/features/external-general-entities",
            "http://xml.org/sax/features/external-parameter-entities",
            "http://apache.org/xml/features/nonvalidating/load-external-dtd")) {
            try { factory.setFeature(feature,false) } catch (_: Exception) {}
        }
        try { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true) } catch (_: Exception) {}
        val reader=factory.newSAXParser().xmlReader
        reader.setEntityResolver { _,_ -> throw SAXException("External entity forbidden") }
        reader.contentHandler=handler
        reader.errorHandler=object:DefaultHandler(){
            override fun error(e:SAXParseException){throw e}
            override fun fatalError(e:SAXParseException){throw e}
        }
        reader.parse(InputSource(StringReader(text)))
    } catch(e: CatalogueException) { throw e }
      catch(e: Exception) { throw CatalogueException("Invalid resource XML",e) }
}

internal fun verifyManifest(bytes: ByteArray, entry: CatalogueEntry) {
    if(bytes.size>256*1024) invalid("Manifest too large")
    var depth=0
    var manifest=false
    var sdk=false
    var watch=false
    var application=false
    var property=false
    var standalone=false
    val stack=ArrayList<String>()
    parseXml(bytes,object:DefaultHandler(){
        override fun startElement(uri:String,localName:String,qName:String,a:Attributes) {
            depth++
            if(uri.isNotEmpty() || depth>3) invalid("Unexpected manifest element")
            val name=localName.ifEmpty{qName}
            val parent=stack.lastOrNull()
            fun av(n:String)=a.getValue(ANDROID,n)
            fun attrsOnly(android:Set<String>, plain:Set<String> = emptySet()){
                for(i in 0 until a.length){
                    val allowed=if(a.getURI(i)==ANDROID) a.getLocalName(i) in android
                        else a.getURI(i).isEmpty() && a.getLocalName(i) in plain
                    if(!allowed) invalid("Unexpected manifest attribute")
                }
            }
            when {
                depth==1 && name=="manifest" -> {
                    if(manifest || a.getValue("package")!=entry.packageId || av("versionCode")?.toIntOrNull()!=entry.versionCode ||
                        av("versionName")!=entry.versionName) invalid("Manifest identity differs from catalogue")
                    // No shared UID or manifest injection attributes.
                    attrsOnly(setOf("versionCode","versionName"),setOf("package"))
                    manifest=true
                }
                depth==2 && parent=="manifest" && name=="uses-sdk" -> {
                    if(sdk || av("minSdkVersion")?.toIntOrNull()!=entry.minSdk ||
                        av("targetSdkVersion")?.toIntOrNull()!=entry.targetSdk) invalid("SDK metadata differs")
                    attrsOnly(setOf("minSdkVersion","targetSdkVersion"))
                    sdk=true
                }
                depth==2 && parent=="manifest" && name=="uses-feature" -> {
                    if(watch || av("name")!="android.hardware.type.watch" || av("required")!="true") invalid("Watch feature required")
                    attrsOnly(setOf("name","required"))
                    watch=true
                }
                depth==2 && parent=="manifest" && name=="application" -> {
                    if(application || av("hasCode")!="false" || av("allowBackup")!="false") invalid("Executable or backup-enabled application forbidden")
                    attrsOnly(setOf("hasCode","label","icon","allowBackup"))
                    application=true
                }
                depth==3 && parent=="application" && name=="property" -> {
                    if(property || av("name")!="com.google.wear.watchface.format.version" ||
                        av("value")?.toIntOrNull()!=entry.declaredWff) invalid("WFF manifest property mismatch")
                    attrsOnly(setOf("name","value"))
                    property=true
                }
                depth==3 && parent=="application" && name=="meta-data" -> {
                    if(standalone || av("name")!="com.google.android.wearable.standalone" || av("value")!="true") invalid("Unexpected application metadata")
                    attrsOnly(setOf("name","value"))
                    standalone=true
                }
                else -> invalid("Unexpected resource-only manifest structure")
            }
            stack.add(name)
        }
        override fun endElement(uri:String,localName:String,qName:String) {
            if(stack.isEmpty()) invalid("Malformed manifest")
            stack.removeAt(stack.lastIndex);depth--
        }
        override fun characters(ch:CharArray,start:Int,length:Int) {
            for(i in start until start+length) if(!ch[i].isWhitespace()) invalid("Unexpected manifest text")
        }
    })
    if(depth!=0 || !manifest || !sdk || !watch || !application || !property || !standalone) invalid("Incomplete resource-only manifest")
}

internal fun verifyPickerInfo(bytes: ByteArray) {
    if(bytes.size>128*1024) invalid("Watch face info too large")
    var depth=0
    var validRoot=false
    var preview=false
    parseXml(bytes,object:DefaultHandler(){
        override fun startElement(uri:String,localName:String,qName:String,a:Attributes) {
            depth++
            val name=localName.ifEmpty{qName}
            if(depth==1) {
                if(uri.isNotEmpty() || name!="WatchFaceInfo") invalid("Invalid watch face info root")
                validRoot=true
            }
            if(depth==2 && name=="Preview") {
                if(preview || a.getValue("value")!="@drawable/preview") invalid("Noncanonical picker resource")
                preview=true
            }
            if(depth>12) invalid("Watch face info nesting limit")
        }
        override fun endElement(uri:String,localName:String,qName:String){depth--}
    })
    if(!validRoot || !preview || depth!=0) invalid("Picker info missing preview")
}

/** Bounded document parsing for the raw XML resource set. A matching hash is
 * necessary but not a substitute for safe handling of malformed documents. */
internal fun verifyResourceXml(bytes: ByteArray,path:String){
    var depth=0
    var nodes=0
    var rootSeen=false
    parseXml(bytes,object:DefaultHandler(){
        override fun startElement(uri:String,localName:String,qName:String,a:Attributes){
            depth++;nodes++
            if(depth>128 || nodes>500_000 || a.length>128) invalid("Resource XML complexity limit")
            if(depth==1){
                val name=localName.ifEmpty{qName}
                if(rootSeen) invalid("Multiple resource XML roots")
                rootSeen=true
                if(path=="res/raw/watchface.xml" && (uri.isNotEmpty() || name!="WatchFace")) invalid("Missing native WatchFace root")
                if(path.startsWith("res/values") && (uri.isNotEmpty() || name!="resources")) invalid("Invalid values root")
            }
        }
        override fun endElement(uri:String,localName:String,qName:String){depth--}
        override fun processingInstruction(target:String,data:String?) {invalid("Resource XML processing instructions forbidden")}
    })
    if(!rootSeen || depth!=0) invalid("Incomplete resource XML")
}
