package app.popcan.store.protocol

object Text {
    fun line(value: String, max: Int): String = clip(value, max) { it.isISOControl() }

    fun block(value: String, max: Int): String = clip(value, max) { it.isISOControl() && it != '\n' }

    private inline fun clip(value: String, max: Int, drop: (Char) -> Boolean): String {
        val out = StringBuilder(minOf(value.length, max))
        var i = 0
        while (i < value.length && out.length < max) {
            val c = value[i]
            when {
                c.isHighSurrogate() && i + 1 < value.length && value[i + 1].isLowSurrogate() -> {
                    if (out.length + 2 > max) break
                    out.append(c).append(value[i + 1])
                    i++
                }
                c.isSurrogate() -> out.append('�')
                !drop(c) -> out.append(c)
            }
            i++
        }
        return out.toString()
    }
}
