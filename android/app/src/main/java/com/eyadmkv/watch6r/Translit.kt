package com.eyadmkv.watch6r

import java.text.Normalizer

/**
 * Arabic written for a 120-byte ASCII frame.
 *
 * The band shows printable ASCII only, so an Arabic notification used to arrive as the app name
 * with no text at all: every letter was dropped before the frame was built. This maps Arabic to
 * Latin letters first, which is a letter mapping and not a new frame format. Everything else the
 * band already does stays: the same 120-byte cap, the same "app: title" shape, the same command.
 *
 * Two rules:
 *  - a character the mapping does not cover becomes "?", so a title never collapses to nothing;
 *  - the mapping is applied per letter and never drops a letter, so no word is left half-written.
 */
object Translit {

    /**
     * Arabic letters, the hamza forms, the ligatures and the Arabic-Indic digits.
     *
     * The emphatics share their Latin letter with their plain counterparts (ص with س, ط with ت,
     * ض with د, ظ with ذ) because the band has no diacritics to tell them apart and a doubled
     * letter would be harder to read than a merged one. ح is h and خ is kh, the usual pairing.
     */
    private val LETTERS: Map<Char, String> = buildMap {
        // hamza and alef
        put('ء', "'")
        put('آ', "aa")
        put('أ', "a")
        put('إ', "i")
        put('ا', "a")
        put('ٱ', "a")
        // consonants
        put('ب', "b")
        put('ت', "t")
        put('ث', "th")
        put('ج', "j")
        put('ح', "h")
        put('خ', "kh")
        put('د', "d")
        put('ذ', "dh")
        put('ر', "r")
        put('ز', "z")
        put('س', "s")
        put('ش', "sh")
        put('ص', "s")
        put('ض', "d")
        put('ط', "t")
        put('ظ', "z")
        put('ع', "'")
        put('غ', "gh")
        put('ف', "f")
        put('ق', "q")
        put('ك', "k")
        put('ل', "l")
        put('م', "m")
        put('ن', "n")
        put('ه', "h")
        put('و', "w")
        put('ي', "y")
        // word endings and the alef maqsura
        put('ى', "a")
        put('ة', "a")
        put('ؤ', "u")
        put('ئ', "i")
        // lam-alef, written as one glyph
        put('\uFEFB', "la")
        put('\uFEFC', "la")
        put('\uFEF7', "la")
        put('\uFEF8', "la")
        put('\uFEF9', "li")
        put('\uFEFA', "li")
        put('\uFEF5', "la")
        put('\uFEF6', "la")
        // Arabic-Indic and Persian digits
        put('٠', "0"); put('١', "1"); put('٢', "2"); put('٣', "3"); put('٤', "4")
        put('٥', "5"); put('٦', "6"); put('٧', "7"); put('٨', "8"); put('٩', "9")
        put('۰', "0"); put('۱', "1"); put('۲', "2"); put('۳', "3"); put('۴', "4")
        put('۵', "5"); put('۶', "6"); put('۷', "7"); put('۸', "8"); put('۹', "9")
        // punctuation the phone keyboards produce
        put('،', ",")
        put('؛', ";")
        put('؟', "?")
        put('٪', "%")
        put('٫', ".")
        put('٬', ",")
        put('۔', ".")
    }

    /** Marks that carry no letter: the short vowels, the shadda, the sukun, the tatweel, the joiners. */
    private val SILENT = setOf(
        '\u064B', '\u064C', '\u064D', '\u064E', '\u064F', '\u0650', '\u0651', '\u0652',
        '\u0653', '\u0654', '\u0655', '\u0656', '\u0657', '\u0658', '\u0670',
        '\u0640',                                   // tatweel: a stretch, not a letter
        '\u200B', '\u200C', '\u200D', '\u200E', '\u200F', '\u061C', '\uFEFF',
    )

    /** The band's alphabet: Latin letters and the digits, nothing else has to survive. */
    fun toLatin(text: String): String = buildString(text.length) {
        var i = 0
        while (i < text.length) {
            val code = text.codePointAt(i)
            val width = Character.charCount(code)
            append(
                when {
                    code in 0x20..0x7E -> code.toChar().toString()
                    Character.isWhitespace(code) -> " "
                    Character.getType(code) == Character.NON_SPACING_MARK.toInt() -> ""  // a mark, not a letter
                    width == 1 && code.toChar() in SILENT -> ""
                    width == 1 -> LETTERS[code.toChar()] ?: foldLatin(code.toChar()) ?: "?"
                    // One character outside the BMP (an emoji, a symbol) is one "?", not one per
                    // surrogate half: a title with a single emoji used to read "??".
                    else -> "?"
                },
            )
            i += width
        }
    }

    /**
     * A Latin letter carrying an accent becomes its plain letter, so "Café" reads "Cafe" instead of
     * "Caf?". Anything that is not Latin returns null and the caller writes "?" for it.
     */
    private fun foldLatin(c: Char): String? {
        if (c.code < 0x00C0) return null                  // below Latin-1 Supplement: not a letter we can fold
        val folded = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
            .filter { it.code in 0x41..0x5A || it.code in 0x61..0x7A }
        return folded.ifEmpty { null }
    }
}
