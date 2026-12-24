package com.intuition.szscooter.core.battery

/** Just enough JSON for the battery's saved state: objects, arrays, numbers, strings, booleans, null. */
internal object BatteryJson {
    fun write(value: Any?): String = StringBuilder().also { put(it, value) }.toString()

    private fun put(out: StringBuilder, v: Any?) {
        when (v) {
            null -> out.append("null")
            is Boolean, is Int, is Long -> out.append(v)
            is Number -> { val d = v.toDouble(); if (d.isFinite()) out.append(d) else out.append("null") }
            is DoubleArray -> { out.append('['); v.forEachIndexed { i, d -> if (i > 0) out.append(','); put(out, d) }; out.append(']') }
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, x) in v) { if (!first) out.append(','); first = false; quote(out, k.toString()); out.append(':'); put(out, x) }
                out.append('}')
            }
            else -> quote(out, v.toString())
        }
    }

    private fun quote(out: StringBuilder, s: String) {
        out.append('"')
        for (c in s) when {
            c == '"' || c == '\\' -> out.append('\\').append(c)
            c < ' ' -> out.append("\\u%04x".format(c.code))
            else -> out.append(c)
        }
        out.append('"')
    }

    /** Null when [text] is not one well-formed JSON object. */
    fun readObject(text: String): Map<String, Any?>? = try {
        val r = Reader(text)
        val v = r.value(0)
        r.end()
        @Suppress("UNCHECKED_CAST") (v as? Map<String, Any?>)
    } catch (_: IllegalArgumentException) { null }

    private class Reader(private val s: String) {
        private var i = 0
        private fun bad(): Nothing = throw IllegalArgumentException("bad JSON at $i")
        private fun space() { while (i < s.length && s[i].isWhitespace()) i++ }
        private fun eat(c: Char): Boolean { space(); if (i < s.length && s[i] == c) { i++; return true }; return false }
        fun end() { space(); if (i != s.length) bad() }

        fun value(depth: Int): Any? {
            if (depth > 16) bad()
            space()
            if (i >= s.length) bad()
            return when (s[i]) {
                '{' -> {
                    i++
                    val m = LinkedHashMap<String, Any?>()
                    if (eat('}')) return m
                    do { space(); val k = string(); if (!eat(':')) bad(); m[k] = value(depth + 1) } while (eat(','))
                    if (!eat('}')) bad()
                    m
                }
                '[' -> {
                    i++
                    val l = ArrayList<Any?>()
                    if (eat(']')) return l
                    do l.add(value(depth + 1)) while (eat(','))
                    if (!eat(']')) bad()
                    l
                }
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> {
                    val from = i
                    while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
                    s.substring(from, i).toDoubleOrNull() ?: bad()
                }
            }
        }

        private fun word(w: String, v: Any?): Any? { if (!s.startsWith(w, i)) bad(); i += w.length; return v }

        private fun string(): String {
            if (i >= s.length || s[i] != '"') bad()
            i++
            val out = StringBuilder()
            while (true) {
                if (i >= s.length) bad()
                val c = s[i++]
                if (c == '"') return out.toString()
                if (c != '\\') { out.append(c); continue }
                if (i >= s.length) bad()
                when (val e = s[i++]) {
                    'n' -> out.append('\n'); 't' -> out.append('\t'); 'r' -> out.append('\r')
                    'b' -> out.append('\b'); 'f' -> out.append('\u000c')
                    'u' -> {
                        if (i + 4 > s.length) bad()
                        out.append((s.substring(i, i + 4).toIntOrNull(16) ?: bad()).toChar()); i += 4
                    }
                    else -> out.append(e)
                }
            }
        }
    }
}
