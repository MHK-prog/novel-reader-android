package com.novelreader.app

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import org.json.JSONArray

@Entity(tableName = "colloquial_rules", indices = [Index("source", unique = true), Index("folderId")])
data class ColloquialRuleRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val source: String,
    val replacement: String,
    val exceptions: String,
    val folderId: Long = 0,
) {
    fun exceptionValues(): List<String> = exceptionValues(JSONArray(exceptions))

    fun toPair() = JSONArray().put(source).put(replacement).also {
        if (exceptions != "[]") it.put(JSONArray(exceptions))
    }

    companion object {
        fun exceptionValues(array: JSONArray?): List<String> = if (array == null) emptyList() else
            (0 until array.length()).map { array.getString(it) }
    }
}

@Entity(tableName = "colloquial_folders", indices = [Index(value = ["parentId", "name"], unique = true)])
data class ColloquialFolderRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val parentId: Long, val name: String)

@Dao
interface ColloquialRuleDao {
    @Query("SELECT * FROM colloquial_rules ORDER BY id")
    fun allRules(): List<ColloquialRuleRow>

    @Query("SELECT * FROM colloquial_rules WHERE folderId = :folder ORDER BY id")
    fun rulesIn(folder: Long): List<ColloquialRuleRow>

    @Query("SELECT * FROM colloquial_rules WHERE source = :source LIMIT 1")
    fun find(source: String): ColloquialRuleRow?

    @Insert
    fun insertRules(rules: List<ColloquialRuleRow>)

    @Update
    fun updateRule(rule: ColloquialRuleRow): Int

    @Query("DELETE FROM colloquial_rules")
    fun clearRules()

    @Query("DELETE FROM colloquial_rules WHERE id = :id")
    fun deleteRule(id: Long)

    @Query("UPDATE colloquial_rules SET folderId = :folder WHERE id = :id")
    fun moveRule(id: Long, folder: Long)

    @Query("SELECT * FROM colloquial_folders WHERE parentId = :parent ORDER BY name COLLATE NOCASE")
    fun foldersIn(parent: Long): List<ColloquialFolderRow>

    @Insert
    fun insertFolder(folder: ColloquialFolderRow): Long
}
