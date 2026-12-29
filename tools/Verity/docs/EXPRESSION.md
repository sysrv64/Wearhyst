# WFF arithmetic verification

This source targets Kotlin/JVM 2.5, with no Android SDK or external runtime dependencies.
It reads expressions from the caller's XML parser (already entity-decoded); syntax is
an explicit allowlist, not a host scripting language. The resolver is responsible for
configuration, references, complications, weather and time; no host clock or live data
is consulted. All syntactic references are exposed even for inactive branches.

Supported values: finite double-precision numbers, strings, booleans and explicit
null. Missing input is not the same as null: callers must fail when they cannot
provide a referenced value. Colors from the WFF RGB/ARGB functions are represented
as signed packed 32-bit ARGB numeric values; callers must interpret them as colors.
Numeric, string and boolean values are not implicitly substituted for one another.
Numeric truth-testing follows WFF's documented zero/nonzero logical behavior.
Arithmetic concatenation of strings is not supported by WFF's numeric +;
use an appropriate WFF text template.

Operations: numeric arithmetic, equality, ordering, ternary, lazy boolean operations,
integer bitwise AND/OR/NOT; documented mathematical, substring, length, decimal
formatting and RGB/ARGB functions. Invalid operands, nonfinite results, reversed bounds,
unrepresentable bitwise operands and channel values outside the byte range fail
explicitly. Division/remainder by zero intentionally fail strict verification instead
of accepting the device's documented integer division fallback of zero.

This is a conservative deterministic evaluator, not an exact device interpreter.
WFF float-versus-int overflow and rounding differ from JVM Double arithmetic;
numberFormat uses ROOT-locale Java DecimalFormat rather than device ICU/locale.
fract uses signed fractional portion (negative inputs deserve target verification).
Unsupported functions include random generation, locale/timezone-dependent ICU
formatting and complication color-list interpolation. They are rejected at compile
time rather than approximated or silently reported as passing. Unknown functions,
operators, data types and invalid reference tokens also fail. Device-specific font,
text-template conversion, image slot state, rendering and OS version compatibility
require independent verification.

Resource limits: source 65,536 UTF-16 units; 16,384 tokens; 128 nesting/tree depth;
16,384 string units; decimal pattern maximum 128 units. AST evaluation uses bounded
depth and no loops on user input except bounded lexical scans and string formatting.

Primary reference:
https://developer.android.com/reference/wear-os/wff/common/attributes/arithmetic-expression
(official Watch Face Format functions and operators; last updated 2026-11-23).
