package com.intuition.szscooter.core.record

/** One line of a table: always a point for decimals, an empty field for what is not known. */
class Csv {
    private val line = StringBuilder()
    private var fields = 0

    private fun next(): StringBuilder {
        if (fields++ > 0) line.append(',')
        return line
    }

    fun add(x: Long?): Csv = apply { next().let { if (x != null) it.append(x) } }
    fun add(x: Int?): Csv = add(x?.toLong())
    fun add(x: Boolean): Csv = add(if (x) 1L else 0L)
    fun add(x: Float?, decimals: Int): Csv = add(x?.toDouble(), decimals)
    fun add(x: Double?, decimals: Int): Csv = apply {
        next()
        if (x != null && !x.isNaN() && !x.isInfinite()) number(line, x, decimals)
    }

    fun add(text: String?): Csv = apply {
        next()
        val clean = text?.replace('\n', ' ')?.replace('\r', ' ') ?: return@apply
        if (clean.any { it == ',' || it == '"' }) line.append('"').append(clean.replace("\"", "\"\"")).append('"')
        else line.append(clean)
    }

    /** The finished line, without its end. The next [add] starts a new one. */
    fun take(): String {
        val s = line.toString()
        line.setLength(0)
        fields = 0
        return s
    }

    companion object {
        private fun number(to: StringBuilder, x: Double, decimals: Int) {
            var scale = 1L
            repeat(decimals) { scale *= 10 }
            val whole = Math.round(Math.abs(x) * scale)
            if (whole == Long.MAX_VALUE) { to.append(x); return }
            if (x < 0 && whole != 0L) to.append('-')
            to.append(whole / scale)
            if (decimals == 0) return
            val rest = (whole % scale).toString()
            to.append('.')
            repeat(decimals - rest.length) { to.append('0') }
            to.append(rest)
        }

        /** The fields of a line written by this class. */
        fun split(line: String): List<String> {
            val fields = ArrayList<String>()
            val field = StringBuilder()
            var quoted = false
            for (c in line) when {
                c == '"' -> { quoted = !quoted; field.append(c) }
                c == ',' && !quoted -> { fields += field.toString(); field.setLength(0) }
                else -> field.append(c)
            }
            fields += field.toString()
            return fields
        }
    }
}
