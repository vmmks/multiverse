package com.vmmks.multiverse.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** One copy of an app, and everything needed to rebuild it. */
data class CloneRecord(
    val id: String,
    val sourcePackage: String,
    val clonePackage: String,
    val label: String,
    /** Plate color behind the original icon, or null to keep the original icon as is. */
    val color: Int?,
    /** A custom picture is stored at [Store.customIconFile]. */
    val customIcon: Boolean,
    /** Badge number, or null for no badge. */
    val badge: Int?,
    val badgeColor: Int,
    /** Version code of the original app this copy was last built from. */
    val sourceVersionCode: Long,
    val createdAt: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("source", sourcePackage).put("pkg", clonePackage).put("label", label)
        .put("color", color ?: JSONObject.NULL).put("customIcon", customIcon)
        .put("badge", badge ?: JSONObject.NULL).put("badgeColor", badgeColor)
        .put("sourceVersion", sourceVersionCode).put("created", createdAt)

    companion object {
        fun fromJson(o: JSONObject) = CloneRecord(
            id = o.getString("id"),
            sourcePackage = o.getString("source"),
            clonePackage = o.getString("pkg"),
            label = o.getString("label"),
            color = if (o.isNull("color")) null else o.getInt("color"),
            customIcon = o.optBoolean("customIcon"),
            badge = if (o.isNull("badge")) null else o.getInt("badge"),
            badgeColor = o.getInt("badgeColor"),
            sourceVersionCode = o.getLong("sourceVersion"),
            createdAt = o.getLong("created"),
        )
    }
}

/** Clone records kept as a JSON file in private storage. */
class Store(private val context: Context) {
    private val file = File(context.filesDir, "clones.json")
    private val lock = Any()

    fun all(): List<CloneRecord> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        runCatching {
            val arr = JSONArray(file.readText())
            List(arr.length()) { CloneRecord.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun upsert(r: CloneRecord) = synchronized(lock) {
        val list = all().filter { it.id != r.id } + r
        save(list)
    }

    fun remove(id: String) = synchronized(lock) {
        save(all().filter { it.id != id })
        customIconFile(id).delete()
    }

    private fun save(list: List<CloneRecord>) {
        val arr = JSONArray()
        list.sortedBy { it.createdAt }.forEach { arr.put(it.toJson()) }
        val tmp = File(file.parentFile, "clones.json.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(arr.toString())
            tmp.delete()
        }
    }

    fun customIconFile(id: String): File = File(File(context.filesDir, "icons").apply { mkdirs() }, "$id.png")
}

/** Small preferences: language, theme and what has been shown already. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("multiverse", Context.MODE_PRIVATE)

    /** "fa" or "en"; defaults to the phone's language (Persian phones get Persian, all others English). */
    var lang: String
        get() = p.getString("lang", null) ?: if (Locale.getDefault().language == "fa") "fa" else "en"
        set(v) = p.edit().putString("lang", v).apply()

    var dark: Boolean
        get() = p.getBoolean("dark", true)
        set(v) = p.edit().putBoolean("dark", v).apply()

    var showSystem: Boolean
        get() = p.getBoolean("showSystem", false)
        set(v) = p.edit().putBoolean("showSystem", v).apply()

    var backupPrompted: Boolean
        get() = p.getBoolean("backupPrompted", false)
        set(v) = p.edit().putBoolean("backupPrompted", v).apply()

    /** Last source version a notification was shown for, per source package. */
    fun notifiedVersion(pkg: String): Long = p.getLong("notified_$pkg", -1)
    fun setNotifiedVersion(pkg: String, v: Long) = p.edit().putLong("notified_$pkg", v).apply()
}
