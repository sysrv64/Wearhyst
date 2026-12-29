# SPDX-License-Identifier: Apache-2.0
#
# Do not keep whole app/vendor packages. Android manifest entry points and the
# Compose, AndroidX, coroutines, Play Services and Conscrypt consumer rules are
# supplied by their respective dependencies and AGP.
#
# AndroidViewModelFactory instantiates Home through its Application constructor;
# the canonical name also forms the default ViewModel/SavedState key.
-keep,allowoptimization class studio.sysrv.wearhyst.Home {
    public <init>(android.app.Application);
}

# Optional native Pack backend uses an exported JNI symbol corresponding to this
# exact class and method. The default portable backend can still be optimized.
# Keep names only for the native bridge if it is present/reachable.
-keepclasseswithmembernames,includedescriptorclasses class studio.sysrv.fastwwf.pack.NativePackCompiler {
    native <methods>;
}

# Push's Android validator invokes SchemaFactory.newInstance(XSD 1.1), not
# Xerces directly. Android JAXP discovers these exact providers through
# META-INF/services and reflective public constructors. Keep the SPI boundary
# rather than all XML or validator code. The platform can call public overrides.
-keep,allowoptimization class org.apache.xerces.jaxp.validation.XMLSchema11Factory {
    public <init>();
    public *;
}
-keep,allowoptimization class org.apache.xerces.jaxp.validation.XMLSchemaFactory {
    public <init>();
    public *;
}
-keep,allowoptimization class org.apache.xerces.jaxp.DocumentBuilderFactoryImpl {
    public <init>();
    public *;
}
-keep,allowoptimization class org.apache.xerces.jaxp.SAXParserFactoryImpl {
    public <init>();
    public *;
}
-keep,allowoptimization class org.apache.xerces.jaxp.datatype.DatatypeFactoryImpl {
    public <init>();
    public *;
}
-keep,allowoptimization class org.apache.xerces.dom.DOMXSImplementationSourceImpl {
    public <init>();
    public *;
}
-keep,allowoptimization class org.apache.xerces.parsers.SAXParser {
    public <init>(...);
    public *;
}

# Xerces 2.12.0's ObjectFactory classes load these constructor-bearing
# XML / XML Schema 1.1 implementations by their fixed binary names. Retain
# only the reflection entry points; their ordinary call graph is optimized.
-keep,allowoptimization class org.apache.xerces.dom.CoreDocumentImpl { <init>(...); }
-keep,allowoptimization class org.apache.xerces.dom.DocumentImpl { <init>(...); }
-keep,allowoptimization class org.apache.xerces.dom.PSVIDocumentImpl { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.dtd.XMLDTDLoader { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.dtd.XMLDTDValidator { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.dtd.XML11DTDProcessor { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.dtd.XML11DTDValidator { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.dv.dtd.DTDDVFactoryImpl { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.dv.dtd.XML11DTDDVFactoryImpl { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.dv.xs.SchemaDVFactoryImpl { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.dv.xs.ExtendedSchemaDVFactoryImpl { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.dv.xs.Schema11DVFactoryImpl { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.xs.XMLSchemaLoader { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.xs.XMLSchemaValidator { <init>(...); }
-keep,allowoptimization class org.apache.xerces.impl.xs.XSMessageFormatter { <init>(...); }
-keep,allowoptimization class org.apache.xerces.parsers.SecureProcessingConfiguration { <init>(...); }
-keep,allowoptimization class org.apache.xerces.parsers.XIncludeAwareParserConfiguration { <init>(...); }
-keep,allowoptimization class org.apache.xerces.parsers.XIncludeParserConfiguration { <init>(...); }
-keep,allowoptimization class org.apache.xerces.parsers.XML11DTDConfiguration { <init>(...); }
-keep,allowoptimization class org.apache.xerces.parsers.XPointerParserConfiguration { <init>(...); }
-keepnames interface org.apache.xerces.xni.parser.XMLParserConfiguration

# XPath 2's ICU4J 4.6 dependency uses named service shims internally; no
# blanket preserve of ICU tables, formatting classes or all methods.
-keep,allowoptimization class com.ibm.icu.impl.ICUCurrencyDisplayInfoProvider { <init>(...); }
-keep,allowoptimization class com.ibm.icu.impl.ICUCurrencyMetaInfo { <init>(...); }
-keep,allowoptimization class com.ibm.icu.impl.ICULangDataTables { <init>(...); }
-keep,allowoptimization class com.ibm.icu.impl.ICURegionDataTables { <init>(...); }
-keep,allowoptimization class com.ibm.icu.text.BreakIteratorFactory { <init>(...); }
-keep,allowoptimization class com.ibm.icu.text.CollatorServiceShim { <init>(...); }
-keep,allowoptimization class com.ibm.icu.text.NumberFormatServiceShim { <init>(...); }
-keep,allowoptimization class com.ibm.icu.text.RbnfScannerProviderImpl { <init>(...); }
-keep,allowoptimization class com.ibm.icu.util.CalendarServiceShim { <init>(...); }
-keep,allowoptimization class com.ibm.icu.util.CurrencyServiceShim { <init>(...); }


# StAX is supplied by the filtered XML API compatibility archive, so keep
# the corresponding SPI provider rather than suppressing its missing classes.
-keep,allowoptimization class org.apache.xerces.stax.XMLEventFactoryImpl {
    public <init>();
    public *;
}
-keepnames class javax.xml.stream.XMLEventFactory
