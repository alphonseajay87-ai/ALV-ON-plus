package com.alveon.plus.ui.components

/** Trims a long description to its first sentence, or to about [max] characters at a word boundary. */
fun shortText(text: String, max: Int = 110): String {
    val t = text.trim().replace(Regex("\\s+"), " ")
    if (t.length <= max) return t
    Regex("^(.{20,$max}?[.!?])(\\s|$)").find(t)?.groupValues?.get(1)?.let { return it }
    val cut = t.substring(0, max).substringBeforeLast(' ')
    return cut.trimEnd(',', ';', ':', '-', ' ') + "…"
}
