package talq.core.settingssync

// A small strict JSON reader for the shared settings file (/.talq-settings.json) and this device's
// sidecar. It is NOT talq.core.net's TalkJson: that one is lenient on purpose for the Talk server's
// PHP answers (numbers as strings, 0/1 as booleans), and a phone that read a settings file TalQ for
// desktop refuses, then wrote it back, would undo desktop's refusal (THE INTEROP RULE). FolderCodec has
// its own reader, specialised to the folders file; this one is general (every object is kept) and is
// kept apart so the folders file's reading cannot change through it.
//
// RFC 8259 only: no comments, no trailing commas, no unquoted names, only the standard escapes, no raw
// control characters in strings, no leading zeros; at most 1024 nested containers (desktop's limit);
// a number that overflows to infinity or underflows to zero is refused; a member name repeated within
// one object is refused (desktop keeps the last of them; neither writer ever repeats one). The caller
// checks that the bytes are valid UTF-8 before handing over the text.

internal sealed interface StrictNode

internal class StrictObject(val members: Map<String, StrictNode>) : StrictNode

/** An array: checked, its content dropped (no valid settings file holds one). */
internal object StrictArray : StrictNode

internal class StrictString(val value: String) : StrictNode

internal class StrictNumber(val value: Double) : StrictNode

internal class StrictBool(val value: Boolean) : StrictNode

internal object StrictNull : StrictNode

/** [text] as one JSON object, or null when it is anything else, or not strict JSON. Never throws. */
internal fun readStrictObject(text: String): StrictObject? = try {
    StrictJsonReader(text).document() as? StrictObject
} catch (e: StrictJsonRefused) {
    null
}

private class StrictJsonRefused : Exception("not strict JSON")

private const val MAX_NESTING = 1024

private class StrictJsonReader(private val s: String) {
    private var pos = 0

    private fun fail(): Nothing = throw StrictJsonRefused()

    fun document(): StrictNode {
        ws()
        val v = value(1)
        ws()
        if (pos != s.length) fail()
        return v
    }

    private fun ws() {
        while (pos < s.length) {
            val c = s[pos]
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++ else return
        }
    }

    private fun peek(): Char {
        if (pos >= s.length) fail()
        return s[pos]
    }

    private fun expect(c: Char) {
        if (pos >= s.length || s[pos] != c) fail()
        pos++
    }

    /** [depth] is the depth the value has if it is a container (the root is 1). */
    private fun value(depth: Int): StrictNode = when (peek()) {
        '{' -> obj(depth)
        '[' -> arr(depth)
        '"' -> StrictString(string())
        't' -> {
            literal("true")
            StrictBool(true)
        }
        'f' -> {
            literal("false")
            StrictBool(false)
        }
        'n' -> {
            literal("null")
            StrictNull
        }
        else -> StrictNumber(number())
    }

    private fun obj(depth: Int): StrictObject {
        if (depth > MAX_NESTING) fail()
        expect('{')
        val members = LinkedHashMap<String, StrictNode>()
        ws()
        if (peek() == '}') {
            pos++
            return StrictObject(members)
        }
        while (true) {
            ws()
            val name = string()
            if (name in members) fail()
            ws()
            expect(':')
            ws()
            members[name] = value(depth + 1)
            ws()
            val c = peek()
            pos++
            if (c == '}') return StrictObject(members)
            if (c != ',') fail()
        }
    }

    private fun arr(depth: Int): StrictArray {
        if (depth > MAX_NESTING) fail()
        expect('[')
        ws()
        if (peek() == ']') {
            pos++
            return StrictArray
        }
        while (true) {
            ws()
            value(depth + 1)
            ws()
            val c = peek()
            pos++
            if (c == ']') return StrictArray
            if (c != ',') fail()
        }
    }

    private fun literal(word: String) {
        if (!s.startsWith(word, pos)) fail()
        pos += word.length
    }

    private fun string(): String {
        expect('"')
        val out = StringBuilder()
        while (true) {
            if (pos >= s.length) fail()
            val c = s[pos]
            when {
                c == '"' -> {
                    pos++
                    return out.toString()
                }
                c == '\\' -> {
                    pos++
                    out.append(escape())
                }
                c < ' ' -> fail()
                else -> {
                    out.append(c)
                    pos++
                }
            }
        }
    }

    private fun escape(): Char {
        if (pos >= s.length) fail()
        return when (s[pos++]) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                if (pos + 4 > s.length) fail()
                var v = 0
                for (k in 0 until 4) v = v * 16 + hexValue(s[pos + k])
                pos += 4
                Char(v)
            }
            else -> fail()
        }
    }

    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> fail()
    }

    /** RFC 8259: -?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?; overflow and underflow refused. */
    private fun number(): Double {
        val start = pos
        if (pos < s.length && s[pos] == '-') pos++
        if (pos >= s.length) fail()
        val lead = s[pos]
        if (lead == '0') {
            pos++
        } else if (lead in '1'..'9') {
            while (pos < s.length && s[pos] in '0'..'9') pos++
        } else {
            fail()
        }
        if (pos < s.length && s[pos] == '.') {
            pos++
            val digits = pos
            while (pos < s.length && s[pos] in '0'..'9') pos++
            if (pos == digits) fail()
        }
        if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
            pos++
            if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
            val digits = pos
            while (pos < s.length && s[pos] in '0'..'9') pos++
            if (pos == digits) fail()
        }
        val text = s.substring(start, pos)
        val d = text.toDoubleOrNull() ?: fail()
        if (!d.isFinite()) fail()
        if (d == 0.0) {
            for (c in text) {
                if (c == 'e' || c == 'E') break
                if (c in '1'..'9') fail()   // a non-zero number that underflowed
            }
        }
        return d
    }
}
