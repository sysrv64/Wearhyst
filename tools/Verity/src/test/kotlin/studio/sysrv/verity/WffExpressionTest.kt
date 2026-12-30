// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.verity

import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import org.w3c.dom.Element

/** Direct executable; optional full catalogue source ZIP tests real corpus syntax. */
object WffExpressionTest {
    @JvmStatic
    fun main(args: Array<String>) {
        var checks = 0
        fun eval(raw: String, values: Map<String, Value> = emptyMap()): Value =
            WffExpression.compile(raw).evaluate { values[it] ?: error("Unresolved $it") }
        fun num(raw: String, expected: Double, values: Map<String, Value> = emptyMap()) {
            val actual = (eval(raw, values) as Value.Num).value
            check(abs(actual - expected) < 1e-8) { "$raw => $actual != $expected" }
            checks++
        }
        fun str(raw: String, expected: String, values: Map<String, Value> = emptyMap()) {
            check(eval(raw, values) == Value.Str(expected)) { "$raw did not equal $expected" }
            checks++
        }
        fun bool(raw: String, expected: Boolean, values: Map<String, Value> = emptyMap()) {
            check(eval(raw, values) == Value.Bool(expected)) { "$raw did not equal $expected" }
            checks++
        }
        fun reject(raw: String) {
            try {
                eval(raw)
                error("Accepted unsafe or unsupported expression: $raw")
            } catch (_: WffExpressionException) {
                checks++
            }
        }
        num("1+2*3", 7.0)
        num("(1+2)*3", 9.0)
        num("-2*-3", 6.0)
        num("3/2", 1.5)
        num("19%7", 5.0)
        num("round(-1.5)", -1.0)
        num("sin(rad(90))", 1.0)
        num("pow(2,3)", 8.0)
        num("fract(2.25)", 0.25)
        num("cbrt(27)", 3.0)
        num("log2(16)", 4.0)
        num("expm1(0)", 0.0)
        num("clamp(900,0,255)", 255.0)
        num("clamp(\"1032\",0,1439)", 1032.0)
        num("clamp(\"-0.5\",\"0\",\"2\")", 0.0)
        num(
            "clamp([COMPLICATION.TEXT],0,1439)",
            1054.0,
            mapOf("COMPLICATION.TEXT" to Value.Str("1054")),
        )
        bool("numberFormat(\"0\",clamp(\"1054\",0,1439)) == \"1054\"", true)
        num("colorRgb(255,0,0)", 0xFFFF0000.toInt().toDouble())
        num("colorArgb(128,255,0,0)", 0x80FF0000.toInt().toDouble())
        num("textLength(\"READY\")", 5.0)
        str("subText(\"abc def\",2,5)", "c d")
        str("numberFormat(\"00\",7)", "07")
        str("numberFormat(\"#,##0\",12345)", "12,345")
        bool("true || [MISSING]", true)
        bool("false && [MISSING]", false)
        bool("!!2", true)
        bool(
            "[COMPLICATION.MONOCHROMATIC_IMAGE] != null",
            false,
            mapOf("COMPLICATION.MONOCHROMATIC_IMAGE" to Value.Null),
        )
        bool(
            "[COMPLICATION.MONOCHROMATIC_IMAGE] != null",
            true,
            mapOf("COMPLICATION.MONOCHROMATIC_IMAGE" to Value.Str("image")),
        )
        num("true ? 42 : 1/0", 42.0)
        num("false ? 1/0 : true ? 17 : 0", 17.0)
        val turnpoint =
            mapOf(
                "REFERENCE.start" to Value.Num(16 * 3600.0 + 33 * 60),
                "REFERENCE.duration" to Value.Num(90 * 60.0),
                "REFERENCE.lcountdown" to Value.Num(125.0),
                "HEART_RATE" to Value.Num(0.0),
                "WEATHER.IS_AVAILABLE" to Value.Bool(false),
            )
        num("round(floor(([REFERENCE.start]+[REFERENCE.duration])/3600)%24)", 18.0, turnpoint)
        num("round(floor(([REFERENCE.start]+[REFERENCE.duration])/60)%60)", 3.0, turnpoint)
        num("round(floor([REFERENCE.lcountdown]/60))", 2.0, turnpoint)
        num("round([REFERENCE.lcountdown]%60)", 5.0, turnpoint)
        str(
            "(clamp([HEART_RATE],0,240)>0 ? numberFormat(\"0\",round(clamp([HEART_RATE],0,240))) : \"--\")",
            "--",
            turnpoint,
        )
        str(
            "([WEATHER.IS_AVAILABLE] && ![WEATHER.IS_ERROR] ? numberFormat(\"0\",[WEATHER.TEMPERATURE]) : \"--\")",
            "--",
            turnpoint,
        )
        val compiled =
            WffExpression.compile("[CONFIGURATION.route] == \"nav\" ? [MINUTE] : [SECOND]")
        check(compiled.variables == setOf("CONFIGURATION.route", "MINUTE", "SECOND"))
        checks++
        listOf(
                "",
                "1 +",
                "1 2",
                "1/0",
                "1%0",
                "sqrt(-1)",
                "1e999",
                "1e",
                "unknown(1)",
                "round(1,2)",
                "pow(1)",
                "1 << 2",
                "1 ^ 2",
                "rand(0,1)",
                "numberFormat(\"0\",\"foo\")",
                "clamp(1,2,0)",
                "clamp(\"NaN\",0,1439)",
                "clamp(\"1x\",0,1439)",
                "clamp(\"1e4\",0,1439)",
                "clamp(true,0,1439)",
                "numberFormat(\"00\",2)+\":\"+numberFormat(\"00\",3)",
                "true+2",
                "\"abc\"<2",
                "\"1\"==1",
                "colorArgb(256,0,0,0)",
                "colorRgb(1.1,0,0)",
                "subText(\"abc\",0,4)",
                "[INVALID / FILE]",
                "[X",
                "\"unterminated",
                "!".repeat(200) + "true",
                "(".repeat(200) + "1" + ")".repeat(200),
                "1+".repeat(200) + "1",
                "1".repeat(WffExpression.MAX_SOURCE + 1),
                "true ? 1 : unknown(1)",
            )
            .forEach(::reject)
        println("WFF expression unit checks: $checks")
        if (args.isNotEmpty()) corpus(File(args[0]))
    }

    private fun corpus(zip: File) {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                isExpandEntityReferences = false
            }
        var count = 0
        var faces = 0
        val errors = linkedMapOf<String, String>()
        ZipFile(zip).use { z ->
            z.entries()
                .asSequence()
                .filter { it.name.endsWith("/res/raw/watchface.xml") }
                .forEach { entry ->
                    faces++
                    val doc = z.getInputStream(entry).use { factory.newDocumentBuilder().parse(it) }
                    val elems = doc.getElementsByTagName("*")
                    fun verify(raw: String) {
                        count++
                        try {
                            WffExpression.compile(raw)
                        } catch (e: WffExpressionException) {
                            errors.putIfAbsent(raw.take(160), e.message.orEmpty())
                        }
                    }
                    for (i in 0 until elems.length) {
                        val elem = elems.item(i) as Element
                        if (elem.tagName == "Expression") verify(elem.textContent.trim())
                        if (elem.tagName == "Parameter" && elem.hasAttribute("expression"))
                            verify(elem.getAttribute("expression"))
                        if (elem.tagName == "Transform" && elem.hasAttribute("value"))
                            verify(elem.getAttribute("value"))
                        for (attr in listOf("color", "tintColor", "resource")) {
                            val raw = elem.getAttribute(attr)
                            if (raw.contains('[') || raw.contains('(')) verify(raw)
                        }
                    }
                }
        }
        errors.entries.take(25).forEach { println("UNSUPPORTED ${it.key}: ${it.value}") }
        println(
            "WFF corpus: $faces face XMLs, $count expression occurrences, ${errors.size} distinct failures"
        )
        check(errors.isEmpty())
    }
}
