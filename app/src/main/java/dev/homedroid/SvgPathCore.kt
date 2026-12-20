package dev.homedroid

/**
 * A small parser for SVG path data (M L H V C Q Z, absolute and relative), so the cat's shapes
 * can be kept as the strings the design was drawn with. No Android imports.
 */
object SvgPathCore {
    /** One absolute segment: M/L take 2 numbers, Q 4, C 6, Z none. */
    data class Seg(val op: Char, val v: FloatArray) {
        override fun equals(other: Any?) = other is Seg && op == other.op && v.contentEquals(other.v)
        override fun hashCode() = op.hashCode() * 31 + v.contentHashCode()
    }

    private val TOKEN = Regex("[MmLlHhVvCcQqZz]|-?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?")

    private fun arity(c: Char) = when (c.uppercaseChar()) { 'M', 'L' -> 2; 'H', 'V' -> 1; 'C' -> 6; 'Q' -> 4; else -> 0 }

    /** Parses [d]; throws [IllegalArgumentException] for a command it does not support or missing numbers. */
    fun parse(d: String): List<Seg> {
        val out = ArrayList<Seg>()
        var x = 0f; var y = 0f; var sx = 0f; var sy = 0f
        var cmd = ' '
        val tokens = TOKEN.findAll(d).map { it.value }.toList()
        var i = 0
        require(TOKEN.replace(d, "").all { it == ' ' || it == ',' || it == '\n' || it == '\t' }) { "unsupported path data: $d" }
        while (i < tokens.size) {
            val t = tokens[i]
            if (t[0].isLetter()) { cmd = t[0]; i++; if (cmd == 'Z' || cmd == 'z') { out += Seg('Z', FloatArray(0)); x = sx; y = sy; continue } }
            else require(cmd != ' ' && arity(cmd) > 0) { "number without command in: $d" }
            val n = arity(cmd)
            require(i + n <= tokens.size && tokens.subList(i, i + n).none { it[0].isLetter() }) { "missing numbers in: $d" }
            val a = FloatArray(n) { tokens[i + it].toFloat() }
            i += n
            val rel = cmd.isLowerCase()
            when (cmd.uppercaseChar()) {
                'M' -> { if (rel) { a[0] += x; a[1] += y }; out += Seg('M', a); x = a[0]; y = a[1]; sx = x; sy = y; cmd = if (rel) 'l' else 'L' }
                'L' -> { if (rel) { a[0] += x; a[1] += y }; out += Seg('L', a); x = a[0]; y = a[1] }
                'H' -> { val nx = if (rel) x + a[0] else a[0]; out += Seg('L', floatArrayOf(nx, y)); x = nx }
                'V' -> { val ny = if (rel) y + a[0] else a[0]; out += Seg('L', floatArrayOf(x, ny)); y = ny }
                'Q' -> { if (rel) { a[0] += x; a[1] += y; a[2] += x; a[3] += y }; out += Seg('Q', a); x = a[2]; y = a[3] }
                'C' -> { if (rel) for (k in 0 until 6 step 2) { a[k] += x; a[k + 1] += y }; out += Seg('C', a); x = a[4]; y = a[5] }
            }
        }
        return out
    }
}
