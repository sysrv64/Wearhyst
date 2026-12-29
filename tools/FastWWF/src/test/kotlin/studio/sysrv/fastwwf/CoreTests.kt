/* SPDX-License-Identifier: Apache-2.0 */
package studio.sysrv.fastwwf

import java.io.File
import java.security.MessageDigest
import java.util.Base64

object CoreTests {
    private fun xml(body: String, config: String = "") =
        ("<WatchFace width=\"480\" height=\"480\">" +
                config +
                "<Scene backgroundColor=\"#000000\">" +
                body +
                "</Scene></WatchFace>")
            .toByteArray()

    private fun group(body: String) =
        "<Group name=\"g\" x=\"0\" y=\"0\" width=\"480\" height=\"480\">$body</Group>"

    private fun image(body: String = "", tint: String = "#FFFFFF") =
        "<PartImage x=\"0\" y=\"0\" width=\"50\" height=\"50\" tintColor=\"$tint\">$body<Image resource=\"mask\"/></PartImage>"

    private fun ref(name: String, value: String) =
        image(
            "<Transform target=\"x\" value=\"${value.replace("&","&amp;").replace("<","&lt;").replace("\"","&quot;")}\"/><Reference name=\"$name\" source=\"x\" defaultValue=\"0\"/>"
        )

    private fun hash(b: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }

    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray())

    private fun exact(b: ByteArray, v: WffVersion = WffVersion.V3): String {
        val r = Compiler.lower(b, v)
        check(r.exact) { r.diagnostics.toString() }
        return r.xml!!.toString(Charsets.UTF_8)
    }

    private fun reject(
        b: ByteArray,
        code: String,
        v: WffVersion = WffVersion.V3,
        opts: LoweringOptions = LoweringOptions(),
    ) {
        val r = Compiler.lower(b, v, opts)
        check(!r.success && r.xml == null && r.diagnostics.any { it.code == code }) { r.toString() }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        var passed = 0
        fun test(name: String, run: () -> Unit) {
            run()
            passed++
            println("PASS $name")
        }
        test("no-op WFF4/5 exact bytes") {
            val b = xml(image())
            check(Compiler.lower(b, WffVersion.V4).xml!!.contentEquals(b))
            check(Compiler.lower(b, WffVersion.V5).xml!!.contentEquals(b))
        }
        test("reference DAG and quote preservation") {
            val b =
                xml(
                    ref("a", "[MINUTE]*2") +
                        ref("b", "[REFERENCE.a]+4") +
                        image("<Transform target=\"y\" value=\"[REFERENCE.b]+[REFERENCE.a]\"/>")
                )
            val r = exact(b)
            check(!r.contains("<Reference"))
            check(r.contains("([MINUTE]*2)"))
            check(r.contains("+4"))
            check(
                Expressions.sources("\"[REFERENCE.quoted]\"+[REFERENCE.real]").map { it.value } ==
                    listOf("REFERENCE.real")
            )
        }
        test("reference cycles/undefined") {
            reject(xml(ref("a", "[REFERENCE.b]") + ref("b", "[REFERENCE.a]")), "REFERENCE_CYCLE")
            reject(xml(ref("a", "[REFERENCE.missing]")), "REFERENCE_UNDEFINED")
        }
        test("reference visibility and localization") {
            val local = group("<Localization timeZone=\"Asia/Almaty\"/>" + ref("a", "[HOUR_0_23]"))
            reject(
                xml(local + image("<Transform target=\"y\" value=\"[REFERENCE.a]\"/>")),
                "REFERENCE_LOCALIZATION",
            )
            val c =
                "<Condition><Expressions><Expression name=\"p\">[MINUTE]==0</Expression></Expressions><Compare expression=\"p\">${ref("a","[MINUTE]")}</Compare></Condition>"
            reject(
                xml(c + image("<Transform target=\"y\" value=\"[REFERENCE.a]\"/>")),
                "REFERENCE_VISIBILITY",
            )
        }
        test("bounded expression expansion") {
            val b =
                xml(
                    ref("a", "[MINUTE]*2") +
                        ref("b", "[REFERENCE.a]+[REFERENCE.a]+[REFERENCE.a]") +
                        image("<Transform target=\"y\" value=\"[REFERENCE.b]+[REFERENCE.b]\"/>")
                )
            reject(b, "REFERENCE_EXPANSION_LIMIT", opts = LoweringOptions(maxExpressionChars = 30))
        }
        test("native palette branches and deterministic output") {
            val config =
                "<UserConfigurations><ListConfiguration id=\"palette\" displayName=\"palette\" defaultValue=\"a\"><ListOption id=\"a\" displayName=\"a\"/><ListOption id=\"b\" displayName=\"b\"/></ListConfiguration></UserConfigurations>"
            val b =
                xml(
                    image(
                        "<Transform target=\"tintColor\" value=\"[CONFIGURATION.palette] == &quot;b&quot; ? colorRgb(1,2,3) : colorRgb(4,5,6)\"/>"
                    ),
                    config,
                )
            val r = exact(b)
            check(r.contains("#010203") && r.contains("#040506"))
            check(!r.contains("colorRgb"))
            check(r.contains("defaultValue=\"a\""))
            check(r == exact(b))
        }
        test("live metric color branches and bounded affine pulse") {
            val a =
                xml(
                    image(
                        "<Transform target=\"tintColor\" value=\"[HEART_RATE] &gt; 100 ? colorRgb(255,0,0) : colorRgb(0,255,0)\"/>"
                    )
                )
            check(exact(a).contains("[HEART_RATE]"))
            val b =
                xml(
                    image(
                        "<Transform target=\"tintColor\" value=\"colorRgb(round(182+(0)*(.79+.21*cos(rad([SECOND]*360)))),round(179+(52)*(.79+.21*cos(rad([SECOND]*360)))),round(255+(0)*(.79+.21*cos(rad([SECOND]*360)))))\"/>"
                    )
                )
            val rr = exact(b)
            for (i in 0..1000) {
                val f = .58 + .42 * i / 1000
                val c = "#B6%02XFF".format(kotlin.math.round(179 + 52 * f).toInt())
                check(rr.contains(c)) { c }
            }
        }
        test("strict fallback, opt-in autosize and ambient tuning") {
            val b =
                xml(
                    "<PartText x=\"0\" y=\"0\" width=\"100\" height=\"30\"><Text isAutoSize=\"TRUE\"><Font family=\"SYNC_TO_DEVICE\" size=\"20\">Hello</Font></Text></PartText>"
                )
            reject(b, "AUTOSIZE_FALLBACK", WffVersion.V2)
            val r = Compiler.lower(b, WffVersion.V2, LoweringOptions(allowLossy = true))
            check(
                r.success &&
                    !r.exact &&
                    r.xml!!.toString(Charsets.UTF_8).contains("ellipsis=\"TRUE\"")
            )
            val tuned =
                xml(
                    group(
                        "<Variant mode=\"AMBIENT\" target=\"alpha\" value=\"0\" duration=\"0.4\"/>"
                    )
                )
            reject(tuned, "AMBIENT_TRANSITION_AUTHORED")
            exact(xml(group("<Variant mode=\"AMBIENT\" target=\"alpha\" value=\"0\"/>")))
        }
        test("mask preserved, unsupported blend/functions/source fail closed") {
            val mask =
                xml(
                    group(
                        "<PartDraw x=\"0\" y=\"0\" width=\"50\" height=\"50\" renderMode=\"MASK\"><Rectangle x=\"0\" y=\"0\" width=\"50\" height=\"50\"><Fill color=\"#FFFFFF\"/></Rectangle></PartDraw>"
                    )
                )
            check(exact(mask, WffVersion.V2).contains("renderMode=\"MASK\""))
            reject(
                xml(image("<Transform target=\"x\" value=\"max(1,[MINUTE])\"/>")),
                "UNSUPPORTED_FUNCTION",
            )
            reject(
                xml(image("<Transform target=\"x\" value=\"[TIMEZONE_OFFSET_MINUTES_DST]\"/>")),
                "DATA_SOURCE_V3",
                WffVersion.V2,
            )
            reject(
                xml(
                    "<Group name=\"g\" x=\"0\" y=\"0\" width=\"50\" height=\"50\" blendMode=\"DST_IN\"/>"
                ),
                "UNSUPPORTED_BLEND_MODE",
                WffVersion.V4,
            )
        }
        test("secure malformed/XXE/limits") {
            reject(
                "<!DOCTYPE WatchFace [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><WatchFace>&x;</WatchFace>"
                    .toByteArray(),
                "UNSAFE_XML",
            )
            reject(byteArrayOf(0xc3.toByte(), 0x28), "INVALID_UTF8")
            reject("<WatchFace>".toByteArray(), "XML_PARSE")
            reject(
                xml(group(group(group(image())))),
                "DEPTH_LIMIT",
                opts = LoweringOptions(maxDepth = 3),
            )
            reject(xml(image().repeat(100)), "NODE_LIMIT", opts = LoweringOptions(maxNodes = 20))
            reject(xml(image()), "INPUT_LIMIT", opts = LoweringOptions(maxInputBytes = 8))
            reject(
                xml(
                    ref("a", "[MINUTE]") +
                        image("<Transform target=\"y\" value=\"[REFERENCE.a]\"/>")
                ),
                "OUTPUT_LIMIT",
                opts = LoweringOptions(maxOutputBytes = 200),
            )
        }
        test("data-only profile source binding and expected hash") {
            val b =
                xml(
                    ref("a", "[MINUTE]*2") +
                        image("<Transform target=\"y\" value=\"[REFERENCE.a]\"/>")
                )
            val header = "FASTWWF_PROFILE\t1\t${hash(b)}\t${b64("test")}\n"
            val rule = "R\ta\t${hash("[MINUTE]*2".toByteArray())}\t${b64("[MINUTE]+[MINUTE]")}\n"
            val profile = DataProfile.parse((header + rule).toByteArray())
            check(profile.supports(hash(b), WffVersion.V3))
            check(!profile.supports("0".repeat(64), WffVersion.V3))
            val r = Compiler.lower(b, WffVersion.V3, LoweringOptions(profile = profile))
            check(r.exact && r.xml!!.toString(Charsets.UTF_8).contains("[MINUTE]+[MINUTE]"))
            val corrupted =
                DataProfile.parse(
                    (header + rule.replace(hash("[MINUTE]*2".toByteArray()), "0".repeat(64)))
                        .toByteArray()
                )
            reject(b, "PROFILE_FAILURE", opts = LoweringOptions(profile = corrupted))
            check(runCatching { DataProfile.parse((header + rule + rule).toByteArray()) }.isFailure)
        }
        println("PASS $passed / $passed focused Kotlin core tests")
    }
}
