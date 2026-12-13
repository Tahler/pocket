package org.onebusaway.pocket.service

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/** A few small values kept between launches: SharedPreferences in the app, memory in tests. */
interface KeyValueStore {
    fun getLong(key: String): Long?

    fun putLong(key: String, value: Long?)

    fun getStringList(key: String): List<String>?

    fun putStringList(key: String, value: List<String>?)
}

/** In memory only: tests, and the demo. */
class MemoryStore : KeyValueStore {
    private val values = mutableMapOf<String, Any>()

    override fun getLong(key: String): Long? = values[key] as? Long

    override fun putLong(key: String, value: Long?) {
        if (value == null) values.remove(key) else values[key] = value
    }

    @Suppress("UNCHECKED_CAST")
    override fun getStringList(key: String): List<String>? = values[key] as? List<String>

    override fun putStringList(key: String, value: List<String>?) {
        if (value == null) values.remove(key) else values[key] = value.toList()
    }
}

/** Backed by the app's SharedPreferences. String lists are kept as JSON arrays, in order. */
class SharedPreferencesStore(context: Context, name: String) : KeyValueStore {
    private val prefs: SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun getLong(key: String): Long? = if (prefs.contains(key)) prefs.getLong(key, 0) else null

    override fun putLong(key: String, value: Long?) {
        prefs.edit().apply { if (value == null) remove(key) else putLong(key, value) }.apply()
    }

    override fun getStringList(key: String): List<String>? {
        val json = prefs.getString(key, null) ?: return null
        return runCatching {
            val array = JSONArray(json)
            List(array.length()) { array.getString(it) }
        }.getOrNull()
    }

    override fun putStringList(key: String, value: List<String>?) {
        prefs.edit().apply {
            if (value == null) remove(key) else putString(key, JSONArray(value).toString())
        }.apply()
    }
}

/** The stops the rider saved ("My Stops"), in the order they saved them. */
class SavedStops(private val store: KeyValueStore) {
    private val _ids = MutableStateFlow(store.getStringList(KEY).orEmpty())
    val ids: StateFlow<List<String>> = _ids.asStateFlow()

    fun contains(id: String): Boolean = id in _ids.value

    /** Saves [id] at the end of the list, or unsaves it. */
    fun toggle(id: String) {
        val now = _ids.value
        val next = if (id in now) now - id else now + id
        _ids.value = next
        store.putStringList(KEY, next)
    }

    fun removeFeed(id: String) {
        val remaining = _ids.value.filterNot { feedId(it) == id }
        _ids.value = remaining
        store.putStringList(KEY, remaining)
    }

    fun removeAll() {
        _ids.value = emptyList()
        store.putStringList(KEY, null)
    }

    companion object {
        const val KEY = "savedStopIDs"
    }
}
