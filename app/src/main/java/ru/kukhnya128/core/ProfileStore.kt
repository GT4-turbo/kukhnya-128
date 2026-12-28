package ru.kukhnya128.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Хранилище одиночных профилей и «Созвездий» (групп vless://) в SharedPreferences. */
object ProfileStore {
    private const val PREFS = "kukhnya"
    private const val KEY_LIST = "profiles_json"
    private const val KEY_SELECTED = "selected_id"
    private const val KEY_CONNECTED = "connected_id"
    private const val KEY_RAW = "raw"

    data class Item(
        val id: String,
        val raw: String,
        val name: String,
    )

    data class Snapshot(
        val items: List<Item>,
        val selectedId: String?,
    ) {
        val selected: Item?
            get() = items.firstOrNull { it.id == selectedId } ?: items.firstOrNull()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context): Snapshot {
        val p = prefs(ctx)
        val items = ArrayList<Item>()
        val json = p.getString(KEY_LIST, null)
        if (!json.isNullOrBlank()) {
            try {
                val arr = JSONArray(json)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val raw = o.optString("raw")
                    val name = o.optString("name")
                    if (id.isNotEmpty() && raw.isNotEmpty()) {
                        items.add(Item(id, raw, name.ifBlank { "Кухня" }))
                    }
                }
            } catch (_: Exception) {}
        } else {
            val oldRaw = p.getString(KEY_RAW, null)?.trim()
            if (!oldRaw.isNullOrEmpty()) {
                val parsed = KeyParser.parse(oldRaw)
                if (parsed is KeyParser.Result.Ok) {
                    val item = Item(UUID.randomUUID().toString(), oldRaw, parsed.profile.title)
                    items.add(item)
                    saveInternal(ctx, items, item.id)
                    return Snapshot(items, item.id)
                }
            }
        }
        val sel = p.getString(KEY_SELECTED, null)
        val fixedSel = if (sel != null && items.any { it.id == sel }) sel else items.firstOrNull()?.id
        return Snapshot(items, fixedSel)
    }

    fun addOrSelect(ctx: Context, raw: String): Item? {
        val clean = raw.trim()
        val parsed = KeyParser.parse(clean)
        if (parsed !is KeyParser.Result.Ok) return null

        val snap = load(ctx)
        val existing = snap.items.firstOrNull { it.raw == clean }
        if (existing != null) {
            select(ctx, existing.id)
            return existing
        }

        val item = Item(
            id = UUID.randomUUID().toString(),
            raw = clean,
            name = parsed.profile.title,
        )
        val next = ArrayList<Item>(snap.items.size + 1)
        next.add(item)
        next.addAll(snap.items)
        saveInternal(ctx, next, item.id)
        return item
    }

    fun addConstellation(ctx: Context, links: List<String>): Int {
        val snap = load(ctx)
        val next = ArrayList<Item>(snap.items)
        var added = 0
        var firstAddedId: String? = null
        for (raw in links) {
            val clean = raw.trim()
            if (!KeyParser.isSupported(clean)) continue
            val parsed = KeyParser.parse(clean)
            if (parsed !is KeyParser.Result.Ok) continue
            val existingIdx = next.indexOfFirst { it.raw == clean }
            if (existingIdx >= 0) {
                next[existingIdx] = next[existingIdx].copy(name = parsed.profile.title)
            } else {
                val item = Item(UUID.randomUUID().toString(), clean, parsed.profile.title)
                next.add(0, item)
                if (firstAddedId == null) firstAddedId = item.id
                added++
            }
        }
        val sel = firstAddedId ?: snap.selectedId ?: next.firstOrNull()?.id
        saveInternal(ctx, next, sel)
        return added
    }

    fun select(ctx: Context, id: String) {
        val snap = load(ctx)
        if (snap.items.any { it.id == id }) {
            saveInternal(ctx, snap.items, id)
        }
    }

    fun remove(ctx: Context, id: String): Snapshot {
        val snap = load(ctx)
        val next = snap.items.filter { it.id != id }
        val nextSel = if (snap.selectedId == id) next.firstOrNull()?.id else snap.selectedId
        saveInternal(ctx, next, nextSel)
        if (getConnectedId(ctx) == id) setConnectedId(ctx, null)
        return Snapshot(next, nextSel)
    }

    fun getConnectedId(ctx: Context): String? = prefs(ctx).getString(KEY_CONNECTED, null)

    fun setConnectedId(ctx: Context, id: String?) {
        val ed = prefs(ctx).edit()
        if (id.isNullOrEmpty()) ed.remove(KEY_CONNECTED) else ed.putString(KEY_CONNECTED, id)
        ed.apply()
    }

    private fun saveInternal(ctx: Context, items: List<Item>, selectedId: String?) {
        val arr = JSONArray()
        for (it in items) {
            val o = JSONObject()
            o.put("id", it.id)
            o.put("raw", it.raw)
            o.put("name", it.name)
            arr.put(o)
        }
        val selRaw = items.firstOrNull { it.id == selectedId }?.raw
        val ed = prefs(ctx).edit()
            .putString(KEY_LIST, arr.toString())
        if (selectedId != null) ed.putString(KEY_SELECTED, selectedId) else ed.remove(KEY_SELECTED)
        if (selRaw != null) ed.putString(KEY_RAW, selRaw) else ed.remove(KEY_RAW)
        ed.apply()
    }
}
