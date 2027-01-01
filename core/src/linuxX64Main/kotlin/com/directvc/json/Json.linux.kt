package com.directvc.json

class JSONException(message: String) : Exception(message)

/** Android reads a JSON null as this value, not as a missing one. */
private object Null { override fun toString() = "null" }

private fun textOf(value: Any): String = value.toString()
private fun numberOf(value: Any?): Number? = when (value) {
    is Number -> value
    is String -> value.toLongOrNull() ?: value.toDoubleOrNull()
    else -> null
}

/** Behaves like Android's org.json for everything the shared code uses, but accepts only strict JSON. */
actual open class JSONObject actual constructor() {
    internal val values = LinkedHashMap<String, Any>()

    actual constructor(text: String) : this() { values.putAll(Parser(text).document().values) }

    actual open fun put(name: String, value: Any?): JSONObject = apply { if (value == null) values.remove(name) else values[name] = value }
    actual open fun put(name: String, value: Int): JSONObject = put(name, value as Any)
    actual open fun put(name: String, value: Long): JSONObject = put(name, value as Any)
    actual open fun put(name: String, value: Boolean): JSONObject = put(name, value as Any)

    val names: Set<String> get() = values.keys.toSet()
    actual open fun has(name: String): Boolean = name in values
    actual open fun remove(name: String): Any? = values.remove(name)
    actual open fun get(name: String): Any = values[name] ?: throw JSONException("No value for $name")
    actual open fun getString(name: String): String = textOf(get(name))
    actual open fun getLong(name: String): Long = numberOf(get(name))?.toLong() ?: throw JSONException("$name is not a number")
    actual open fun getJSONArray(name: String): JSONArray = get(name) as? JSONArray ?: throw JSONException("$name is not a list")

    actual open fun optString(name: String): String = optString(name, "")
    actual open fun optString(name: String, fallback: String): String = values[name]?.let(::textOf) ?: fallback
    actual open fun optInt(name: String, fallback: Int): Int = numberOf(values[name])?.toInt() ?: fallback
    actual open fun optLong(name: String, fallback: Long): Long = numberOf(values[name])?.toLong() ?: fallback
    actual open fun optBoolean(name: String, fallback: Boolean): Boolean = when (val value = values[name]) {
        is Boolean -> value
        is String -> value.lowercase().toBooleanStrictOrNull() ?: fallback
        else -> fallback
    }

    override fun toString(): String = values.entries.joinToString(",", "{", "}") { quote(it.key) + ":" + write(it.value) }
}

actual open class JSONArray actual constructor() {
    internal val items = mutableListOf<Any>()

    actual constructor(items: Collection<*>) : this() { items.forEach(::put) }

    actual open fun put(value: Any?): JSONArray = apply { items.add(value ?: Null) }
    actual open fun length(): Int = items.size
    actual open fun getJSONObject(index: Int): JSONObject =
        items.getOrNull(index) as? JSONObject ?: throw JSONException("Item $index is not an object")

    override fun toString(): String = items.joinToString(",", "[", "]", transform = ::write)
}

private fun write(value: Any): String = when (value) {
    is Number, is Boolean, is JSONObject, is JSONArray, Null -> value.toString()
    else -> quote(value.toString())
}

private fun quote(text: String): String = buildString(text.length + 2) {
    append('"')
    for (char in text) when {
        char == '"' || char == '\\' -> append('\\').append(char)
        char < ' ' -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
        else -> append(char)
    }
    append('"')
}

/** Messages come from other people, so nesting is limited and anything unusual is refused. */
private class Parser(private val text: String) {
    private var at = 0

    fun document(): JSONObject {
        val value = value(depth = 0) as? JSONObject ?: fail()
        skipSpace()
        if (at != text.length) fail()
        return value
    }

    private fun fail(): Nothing = throw JSONException("Invalid JSON at character $at")

    private fun skipSpace() { while (at < text.length && text[at] in " \t\r\n") at++ }

    private fun next(): Char { skipSpace(); return text.getOrNull(at) ?: fail() }

    private fun take(char: Char): Boolean = (next() == char).also { if (it) at++ }

    private fun expect(char: Char) { if (!take(char)) fail() }

    private fun value(depth: Int): Any {
        if (depth > MAX_DEPTH) fail()
        return when (next()) {
            '{' -> JSONObject().also { result ->
                items('{', '}') {
                    val name = string()
                    expect(':')
                    result.put(name, value(depth + 1))
                }
            }
            '[' -> JSONArray().also { result -> items('[', ']') { result.put(value(depth + 1)) } }
            '"' -> string()
            else -> word()
        }
    }

    private inline fun items(open: Char, close: Char, item: () -> Unit) {
        expect(open)
        if (take(close)) return
        do item() while (take(','))
        expect(close)
    }

    private fun word(): Any {
        val start = at
        while (at < text.length && (text[at].isLetterOrDigit() || text[at] in "+-.")) at++
        return when (val word = text.substring(start, at)) {
            "true" -> true
            "false" -> false
            "null" -> Null
            else -> {
                if (!NUMBER.matches(word)) fail()
                word.toIntOrNull() ?: word.toLongOrNull() ?: word.toDouble()
            }
        }
    }

    private fun string(): String {
        expect('"')
        return buildString {
            while (true) {
                val char = text.getOrNull(at++) ?: fail()
                when {
                    char == '"' -> return@buildString
                    char < ' ' -> fail()
                    char == '\\' -> append(escaped())
                    else -> append(char)
                }
            }
        }
    }

    private fun escaped(): Char = when (val char = text.getOrNull(at++) ?: fail()) {
        '"', '\\', '/' -> char
        'n' -> '\n'
        't' -> '\t'
        'r' -> '\r'
        'b' -> '\b'
        'f' -> '\u000C'
        'u' -> {
            val digits = if (at + 4 <= text.length) text.substring(at, at + 4) else fail()
            if (!digits.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail()
            at += 4
            digits.toInt(16).toChar()
        }
        else -> fail()
    }

    private companion object {
        const val MAX_DEPTH = 32
        val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
    }
}
