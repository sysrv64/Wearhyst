/* SPDX-License-Identifier: Apache-2.0 */
package studio.sysrv.fastwwf

/** Minimum platform level for these WFF declarations. */
enum class WffVersion(val number: Int, val apiLevel: Int, val wearOs: String) {
    V2(2, 34, "5"),
    V3(3, 35, "5.1"),
    V4(4, 36, "6"),
    V5(5, 37, "7");

    companion object {
        @JvmStatic
        fun fromNumber(number: Int): WffVersion =
            entries.firstOrNull { it.number == number }
                ?: throw IllegalArgumentException("Unsupported WFF version $number")
    }
}

enum class Severity {
    INFO,
    WARNING,
    ERROR,
}

/** WARNING means an explicit, documented behavioral degradation, never a validation failure. */
data class Diagnostic(
    val severity: Severity,
    val code: String,
    val message: String,
    val location: String? = null,
    val count: Int = 1,
)

data class LoweringOptions
@JvmOverloads
constructor(
    val allowLossy: Boolean = false,
    val maxInputBytes: Int = 16 * 1024 * 1024,
    val maxOutputBytes: Int = 32 * 1024 * 1024,
    val maxExpressionChars: Int = 262_144,
    val maxNodes: Int = 300_000,
    val maxDepth: Int = 128,
    val maxColorBranches: Int = 512,
    /** Verified finite profiles may be applied only to exact fingerprinted inputs. */
    val useKnownProfiles: Boolean = true,
    val profile: CompatibilityProfile? = null,
) {
    init {
        require(maxInputBytes in 1..(64 * 1024 * 1024))
        require(maxOutputBytes in 1..(128 * 1024 * 1024))
        require(maxExpressionChars in 1..1_048_576)
        require(maxNodes in 1..1_000_000)
        require(maxDepth in 1..256)
        require(maxColorBranches in 1..2048)
    }
}

/**
 * Compiler result. XML is absent on any unsupported or unsafe transformation. A successful lowering
 * is a semantic pass, not an official schema-validation or on-watch rendering certificate. Run the
 * official validator on XML before packaging.
 */
data class LoweringResult(
    val target: WffVersion,
    val xml: ByteArray?,
    val diagnostics: List<Diagnostic>,
) {
    val success: Boolean
        get() = xml != null && diagnostics.none { it.severity == Severity.ERROR }

    val exact: Boolean
        get() = success && diagnostics.none { it.severity == Severity.WARNING }
}

internal class LoweringFailure(val diagnostic: Diagnostic) : RuntimeException(diagnostic.message)

internal class Session(val target: WffVersion, val options: LoweringOptions) {
    val diagnostics = mutableListOf<Diagnostic>()

    fun info(code: String, message: String, count: Int = 1) {
        diagnostics += Diagnostic(Severity.INFO, code, message, count = count)
    }

    fun warn(code: String, message: String, count: Int = 1, location: String? = null) {
        val d = Diagnostic(Severity.WARNING, code, message, location, count)
        if (!options.allowLossy) throw LoweringFailure(d.copy(severity = Severity.ERROR))
        diagnostics += d
    }

    fun fail(code: String, message: String, location: String? = null): Nothing =
        throw LoweringFailure(Diagnostic(Severity.ERROR, code, message, location))
}
