package com.novelreader.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import java.io.File

class ColloquializerStore(
    private val context: Context,
    private val legacyStorage: NovelStorage,
    private val preferences: SharedPreferences,
    private val database: LibraryRoomDatabase,
) {
    private val dao = database.colloquialRules()
    @Volatile private var ready = false

    fun isInstalled() = rulesReady().let { dao.allRules().isNotEmpty() }
    fun isEnabled() = preferences.getBoolean("enabled.colloquializer", false)
    fun setEnabled(enabled: Boolean) = preferences.edit().putBoolean("enabled.colloquializer", enabled).apply()

    fun readRules(): String = allRules().fold(JSONArray()) { array, row -> array.put(row.toPair()) }.toString()
    internal fun allRules(): List<ColloquialRuleRow> = rulesReady().let { dao.allRules() }
    internal fun find(source: String): ColloquialRuleRow? = rulesReady().let { dao.find(source.trim()) }
    internal fun rulesIn(folder: Long) = rulesReady().let { dao.rulesIn(folder) }
    internal fun foldersIn(parent: Long) = rulesReady().let { dao.foldersIn(parent) }

    internal fun createFolder(parent: Long, name: String) {
        rulesReady()
        require(name.isNotBlank()) { "نام پوشه را بنویس." }
        require(dao.foldersIn(parent).none { it.name.equals(name, true) }) { "پوشه‌ای با این نام وجود دارد." }
        dao.insertFolder(ColloquialFolderRow(parentId = parent, name = name))
    }

    internal fun moveRules(ids: Set<Long>, folder: Long) {
        rulesReady()
        database.runInTransaction(Runnable { ids.forEach { dao.moveRule(it, folder) } })
    }

    internal fun deleteRules(ids: Set<Long>) {
        rulesReady()
        database.runInTransaction(Runnable { ids.forEach(dao::deleteRule) })
    }

    @Throws(Exception::class)
    fun savePair(existing: ColloquialRuleRow?, folder: Long, source: String, replacement: String, exceptions: List<String>) {
        rulesReady()
        val key = source.trim()
        require(key.isNotEmpty()) { "عبارت مبدأ خالی است." }
        val match = dao.find(key)
        require(existing == null || match == null || match.id == existing.id) { "این عبارت مبدأ از قبل وجود دارد." }
        val old = existing ?: match
        val rule = ColloquialRuleRow(old?.id ?: 0, key, replacement, JSONArray(exceptions).toString(), old?.folderId ?: folder)
        transform("", JSONArray().put(rule.toPair()).toString())
        if (old == null) dao.insertRules(listOf(rule))
        else check(dao.updateRule(rule) == 1) { "این جفت دیگر در فهرست نیست." }
        setEnabled(true)
    }

    @Throws(Exception::class)
    fun saveRules(json: String) {
        rulesReady()
        val rules = parse(json)
        transform("", json)
        database.runInTransaction(Runnable {
            val existing = dao.allRules().associateBy { it.source }
            val incoming = rules.mapTo(HashSet()) { it.source }
            existing.values.filter { it.source !in incoming }.forEach { dao.deleteRule(it.id) }
            val added = ArrayList<ColloquialRuleRow>()
            for (rule in rules) {
                val old = existing[rule.source]
                if (old == null) added.add(rule)
                else dao.updateRule(rule.copy(id = old.id, folderId = old.folderId))
            }
            if (added.isNotEmpty()) dao.insertRules(added)
        })
        if (rules.isNotEmpty()) setEnabled(true)
    }

    fun transform(text: String): String = transform(text, readRules())
    fun transform(text: String, json: String): String =
        TextReplacementEngine.transform(text, json, suffixTable(), prefixTable())

    internal fun suffixTable() = preferences.getString("colloquializer.past_suffixes", null) ?: PastSuffixTable.defaults
    internal fun prefixTable() = preferences.getString("colloquializer.present_prefixes", null) ?: PastSuffixTable.prefixDefaults

    internal fun saveSuffixTable(value: String) {
        PastSuffixTable.parse(value)
        preferences.edit().putString("colloquializer.past_suffixes", value.trim()).apply()
    }

    internal fun savePrefixTable(value: String) {
        PastSuffixTable.parsePrefixes(value)
        preferences.edit().putString("colloquializer.present_prefixes", value.trim()).apply()
    }

    private fun parse(json: String): List<ColloquialRuleRow> {
        val array = JSONArray(json)
        require(array.length() <= 10_000) { "حداکثر ۱۰٬۰۰۰ قانون مجاز است." }
        val rows = (0 until array.length()).map { index ->
            val pair = array.getJSONArray(index)
            require(pair.length() in 2..3 && pair.opt(0) is String && pair.opt(1) is String)
            val source = pair.getString(0).trim()
            require(source.isNotEmpty())
            val values = if (pair.length() == 3) pair.getJSONArray(2) else JSONArray()
            require((0 until values.length()).all { values.opt(it) is String && values.getString(it).isNotBlank() })
            ColloquialRuleRow(source = source, replacement = pair.getString(1), exceptions = values.toString())
        }
        return rows.distinctBy { it.source }
    }

    @Synchronized
    private fun rulesReady() {
        if (ready) return
        if (!preferences.getBoolean("colloquializer.rules_in_room", false)) {
            val prior = File(context.filesDir, "colloquializer/rules.json")
            val json = if (prior.isFile) prior.readText() else
                runCatching { legacyStorage.readPluginFile("colloquializer", "rules.json") }.getOrNull()
            if (json != null) {
                val rules = parse(json)
                database.runInTransaction(Runnable {
                    if (dao.allRules().isEmpty() && rules.isNotEmpty()) dao.insertRules(rules)
                })
            }
            preferences.edit().putBoolean("colloquializer.rules_in_room", true).commit()
        }
        ready = true
    }
}
