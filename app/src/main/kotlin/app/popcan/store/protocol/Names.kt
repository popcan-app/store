package app.popcan.store.protocol

object Names {
    fun isPackage(value: String): Boolean {
        if (value.length !in 3..Protocol.MAX_PACKAGE) return false
        var segments = 0
        var start = true
        for (c in value) {
            when {
                start -> {
                    if (!c.isAsciiLetter()) return false
                    start = false
                    segments++
                }
                c == '.' -> start = true
                !(c.isAsciiLetter() || c in '0'..'9' || c == '_') -> return false
            }
        }
        return !start && segments >= 2
    }

    fun isId(value: String): Boolean =
        value.length in 1..Protocol.MAX_ID && value.all { it.isAsciiLetter() || it in '0'..'9' || it in "._-" }

    fun isEmail(value: String): Boolean {
        if (value.length !in 3..Protocol.MAX_EMAIL) return false
        if (value.any { it <= ' ' || it >= '\u007f' || it in "\"\\<>(),:;[]" }) return false
        val at = value.indexOf('@')
        return at in 1..<value.length - 1 && value.indexOf('@', at + 1) < 0
    }

    fun isPermission(value: String): Boolean =
        value.length in 1..Protocol.MAX_PERMISSION && value.all { it.isAsciiLetter() || it in '0'..'9' || it in "._-" }

    fun isPageToken(value: String): Boolean =
        value.length in 1..Protocol.MAX_PAGE_TOKEN && value.all { it.isAsciiLetter() || it in '0'..'9' || it in "+/=_-.:~%" }

    fun isHex(value: String, length: Int): Boolean =
        value.length == length && value.all { it in '0'..'9' || it in 'a'..'f' }

    fun isQuery(value: String): Boolean =
        value.isNotBlank() && value.length <= Protocol.MAX_QUERY && value.none { it.isISOControl() || it.isSurrogate() && !paired(value) }

    private fun paired(value: String): Boolean {
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c.isLowSurrogate()) return false
            if (c.isHighSurrogate()) {
                if (i + 1 >= value.length || !value[i + 1].isLowSurrogate()) return false
                i++
            }
            i++
        }
        return true
    }

    private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'
}
