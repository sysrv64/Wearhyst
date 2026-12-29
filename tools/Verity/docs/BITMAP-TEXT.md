# Bitmap text in the Verity host renderer

WFF has separate bitmap-family declarations and rendering instances. Verity now
models a bounded single-line instance with a whole Word match or unambiguous
individual Character glyphs. Declared glyph dimensions must agree with the
native PNG resolution or an integer, uniform-density multiple. The requested
bitmap font size must equal the declared glyph height. It uses the same
bilinear resource scaling as PartImage, applies the authored optional color
to source alpha, and follows fixed horizontal and vertical alignment.

Mixed word matching, scaled font sizes, auto-size, multiline and baseline
shaping are intentionally BLOCKED rather than guessed. Missing and duplicate
glyph definitions produce diagnostics. Package verification also checks
Character and Word resource references. WFF schema validation, the official
memory evaluator and Watch Face Push validation remain independent gates.

The host uses Java2D, not the Wear OS OEM renderer. Pixel agreement in this
model and acceptance by the official validator do not certify device refresh
rate, real memory consumption or native font placement on individual OEMs.

Official references:

- https://developer.android.com/reference/wear-os/wff/bitmap-fonts
- https://developer.android.com/reference/wear-os/wff/group/part/text/bitmap-font
- https://developer.android.com/reference/wear-os/wff/group/part/text/text
- https://developer.android.com/training/wearables/wff/memory-usage
