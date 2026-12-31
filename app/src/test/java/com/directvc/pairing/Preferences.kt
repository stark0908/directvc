package com.directvc.pairing

import android.content.SharedPreferences
import java.lang.reflect.Proxy

/** Models commit failure after preference memory has changed, with separate disk data. */
internal class Preferences(initial: Map<String, Any> = emptyMap()) {
    val memory = initial.toMutableMap()
    val disk = initial.toMutableMap()
    var succeeds = true
    var commits = 0
    var applies = 0
    var edits = 0

    val prefs = proxy(SharedPreferences::class.java) { name, args ->
        when (name) {
            "getString", "getBoolean" -> memory[args[0]] ?: args[1]
            "edit" -> {
                edits++
                val changes = mutableMapOf<String, Any?>()
                var clear = false
                lateinit var editor: SharedPreferences.Editor
                editor = proxy(SharedPreferences.Editor::class.java) { method, values ->
                    when (method) {
                        "putString", "putBoolean" -> { changes[values[0] as String] = values[1]; editor }
                        "remove" -> { changes[values[0] as String] = null; editor }
                        "clear" -> { clear = true; editor }
                        "commit", "apply" -> {
                            if (clear) memory.clear()
                            changes.forEach { (key, value) ->
                                if (value == null) memory.remove(key) else memory[key] = value
                            }
                            if (method == "apply") applies++ else commits++
                            if (succeeds) { disk.clear(); disk.putAll(memory) }
                            if (method == "commit") succeeds else null
                        }
                        else -> error("Unexpected editor method: $method")
                    }
                }
                editor
            }
            else -> error("Unexpected preferences method: $name")
        }
    }

    private fun <T : Any> proxy(type: Class<T>, call: (String, Array<out Any?>) -> Any?): T =
        type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        })!!
}
