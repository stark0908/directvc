package com.directvc.json

/** The part of Android's org.json that the shared code uses. Android keeps its own implementation. */
expect open class JSONObject() {
    constructor(text: String)
    open fun put(name: String, value: Any?): JSONObject
    open fun put(name: String, value: Int): JSONObject
    open fun put(name: String, value: Long): JSONObject
    open fun put(name: String, value: Boolean): JSONObject
    open fun has(name: String): Boolean
    open fun remove(name: String): Any?
    open fun get(name: String): Any
    open fun getString(name: String): String
    open fun getLong(name: String): Long
    open fun getJSONArray(name: String): JSONArray
    open fun optString(name: String): String
    open fun optString(name: String, fallback: String): String
    open fun optInt(name: String, fallback: Int): Int
    open fun optLong(name: String, fallback: Long): Long
    open fun optBoolean(name: String, fallback: Boolean): Boolean
}

expect open class JSONArray() {
    constructor(items: Collection<*>)
    open fun put(value: Any?): JSONArray
    open fun length(): Int
    open fun getJSONObject(index: Int): JSONObject
}
