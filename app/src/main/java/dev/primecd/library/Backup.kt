package dev.primecd.library

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Playlists, history, settings and the like in one zip, to move to a new phone.
 * The account and the downloads stay out: the first is a secret, the second are files on this phone.
 */
object Backup {
    private val FILES = listOf("history.json", "playlists.json", "playlog.tsv")
    private val PREFS = listOf("settings", "dislikes", "search", "wave")
    private const val COVERS = "covers/"
    private const val MARK = "prime-cd-backup.json"

    fun write(context: Context, uri: Uri): Int {
        var count = 0
        context.contentResolver.openOutputStream(uri, "wt")!!.use { out ->
            ZipOutputStream(out).use { zip ->
                fun put(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry(); count++ }
                put(MARK, JSONObject().put("version", 1).put("created", System.currentTimeMillis()).toString().toByteArray())
                FILES.map { File(context.filesDir, it) }.filter { it.isFile }.forEach { put(it.name, it.readBytes()) }
                File(context.filesDir, "covers").listFiles()?.filter { it.isFile }?.forEach { put(COVERS + it.name, it.readBytes()) }
                PREFS.forEach { name ->
                    val all = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
                    if (all.isNotEmpty()) put("prefs/$name.json", prefsJson(all).toString().toByteArray())
                }
            }
        }
        return count
    }

    /** Puts the backup in place; the app must restart afterwards, since the stores are already loaded. */
    fun restore(context: Context, uri: Uri) {
        val entries = mutableMapOf<String, ByteArray>()
        context.contentResolver.openInputStream(uri)!!.use { input ->
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    // Only names we wrote: nothing may land outside the app's folders.
                    if (!e.isDirectory && e.name.length < 200 && !e.name.contains("..")) entries[e.name] = zip.readBytes()
                }
            }
        }
        require(MARK in entries) { "Это не резервная копия Prime CD" }
        FILES.forEach { name -> entries[name]?.let { File(context.filesDir, name).writeBytes(it) } }
        val covers = File(context.filesDir, "covers").apply { mkdirs() }
        entries.filterKeys { it.startsWith(COVERS) }.forEach { (name, bytes) ->
            val file = File(covers, name.removePrefix(COVERS))
            if (file.parentFile == covers) file.writeBytes(bytes)
        }
        PREFS.forEach { name ->
            val json = entries["prefs/$name.json"] ?: return@forEach
            val edit = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            val o = JSONObject(String(json))
            for (key in o.keys()) {
                val v = o.getJSONObject(key)
                when (v.getString("t")) {
                    "b" -> edit.putBoolean(key, v.getBoolean("v"))
                    "i" -> edit.putInt(key, v.getInt("v"))
                    "l" -> edit.putLong(key, v.getLong("v"))
                    "f" -> edit.putFloat(key, v.getDouble("v").toFloat())
                    "s" -> edit.putString(key, v.getString("v"))
                    "ss" -> edit.putStringSet(key, v.getJSONArray("v").let { a -> (0 until a.length()).map(a::getString).toSet() })
                }
            }
            edit.commit()
        }
    }

    private fun prefsJson(all: Map<String, *>): JSONObject {
        val o = JSONObject()
        for ((k, v) in all) {
            val (t, value) = when (v) {
                is Boolean -> "b" to v
                is Int -> "i" to v
                is Long -> "l" to v
                is Float -> "f" to v.toDouble()
                is String -> "s" to v
                is Set<*> -> "ss" to JSONArray(v.map { it.toString() })
                else -> continue
            }
            o.put(k, JSONObject().put("t", t).put("v", value))
        }
        return o
    }

    fun restart(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)!!
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        Runtime.getRuntime().exit(0)
    }
}
