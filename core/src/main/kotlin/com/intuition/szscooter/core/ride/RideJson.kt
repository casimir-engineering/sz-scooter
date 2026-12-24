package com.intuition.szscooter.core.ride

/** Just enough JSON for the saved state of the ride side: objects, arrays, numbers, strings, booleans, null. */
internal object RideJson {
    /** Map<String, Any?>, List<Any?>, Double, String, Boolean or null. Throws on anything malformed. */
    fun parse(text: String): Any? {
        val p = Parser(text)
        val value = p.value(0)
        p.end()
        return value
    }

    fun parseObject(text: String?): Map<*, *>? =
        if (text.isNullOrBlank()) null else try { parse(text) as? Map<*, *> } catch (_: IllegalArgumentException) { null }

    fun string(s: String): String {
        val b = StringBuilder(s.length + 16).append('"')
        for (c in s) when {
            c == '"' || c == '\\' -> b.append('\\').append(c)
            c < ' ' -> b.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> b.append(c)
        }
        return b.append('"').toString()
    }

    /** [x] rounded to [decimals]; what is not a number becomes null. */
    fun number(x: Double?, decimals: Int = 3): String {
        if (x == null || x.isNaN() || x.isInfinite()) return "null"
        var scale = 1.0
        repeat(decimals) { scale *= 10.0 }
        if (Math.abs(x) * scale > 9e15) return x.toString()
        val r = Math.round(x * scale) / scale
        return if (r == Math.rint(r)) r.toLong().toString() else r.toString()
    }

    fun numbers(xs: DoubleArray): String = xs.joinToString(",", "[", "]") { if (it.isNaN() || it.isInfinite()) "null" else it.toString() }

    fun Any?.num(): Double? = this as? Double

    /** The list as numbers, or null unless it has exactly [size] of them. */
    fun Any?.nums(size: Int): DoubleArray? {
        val list = this as? List<*> ?: return null
        if (list.size != size) return null
        return DoubleArray(size) { list[it] as? Double ?: return null }
    }

    private class Parser(private val s: String) {
        private var i = 0

        private fun fail(): Nothing = throw IllegalArgumentException("Bad JSON at $i")
        private fun blank() { while (i < s.length && s[i].isWhitespace()) i++ }
        private fun peek(): Char { blank(); return if (i < s.length) s[i] else fail() }
        private fun expect(c: Char) { if (peek() != c) fail(); i++ }
        private fun word(w: String) { if (!s.startsWith(w, i)) fail(); i += w.length }

        fun end() { blank(); if (i != s.length) fail() }

        fun value(depth: Int): Any? {
            if (depth > 20) fail()
            return when (peek()) {
                '{' -> {
                    i++
                    val map = LinkedHashMap<String, Any?>()
                    if (peek() == '}') { i++; return map }
                    while (true) {
                        blank()
                        val key = text()
                        expect(':')
                        map[key] = value(depth + 1)
                        if (peek() == ',') i++ else { expect('}'); return map }
                    }
                    @Suppress("UNREACHABLE_CODE") map
                }
                '[' -> {
                    i++
                    val list = ArrayList<Any?>()
                    if (peek() == ']') { i++; return list }
                    while (true) {
                        list.add(value(depth + 1))
                        if (peek() == ',') i++ else { expect(']'); return list }
                    }
                    @Suppress("UNREACHABLE_CODE") list
                }
                '"' -> text()
                't' -> { word("true"); true }
                'f' -> { word("false"); false }
                'n' -> { word("null"); null }
                else -> {
                    val from = i
                    while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
                    s.substring(from, i).toDoubleOrNull() ?: fail()
                }
            }
        }

        private fun text(): String {
            if (i >= s.length || s[i] != '"') fail()
            i++
            val b = StringBuilder()
            while (true) {
                if (i >= s.length) fail()
                val c = s[i++]
                if (c == '"') return b.toString()
                if (c != '\\') { b.append(c); continue }
                if (i >= s.length) fail()
                when (val e = s[i++]) {
                    'n' -> b.append('\n')
                    't' -> b.append('\t')
                    'r' -> b.append('\r')
                    'b' -> b.append('\b')
                    'f' -> b.append('\u000c')
                    'u' -> {
                        if (i + 4 > s.length) fail()
                        b.append((s.substring(i, i + 4).toIntOrNull(16) ?: fail()).toChar())
                        i += 4
                    }
                    else -> b.append(e)
                }
            }
        }
    }
}
