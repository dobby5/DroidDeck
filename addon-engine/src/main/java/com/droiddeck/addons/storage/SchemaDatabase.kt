package com.droiddeck.addons.storage

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.droiddeck.addons.format.Json
import com.droiddeck.addons.format.list
import com.droiddeck.addons.format.long
import com.droiddeck.addons.format.obj
import java.io.Closeable
import java.io.File

class SchemaException(message: String) : IllegalArgumentException(message)

/**
 * `storage/schema.json`: the tables an add-on keeps, as of [version], and the steps that bring older data up to it.
 * Every table has an implicit `id` integer key. Column types are `integer`, `real`, `text`, `boolean` and `json`.
 */
class StorageSchema(val version: Int, val tables: Map<String, Table>, val migrations: List<Migration>) {
    class Table(val columns: Map<String, String>, val indexes: List<List<String>>)

    class Migration(val version: Int, val steps: List<Map<String, Any?>>)

    companion object {
        val NAME = Regex("[a-z][a-z0-9_]{0,31}")
        val TYPES = setOf("integer", "real", "text", "boolean", "json")
        private val STEPS = setOf("createTable", "addColumn", "dropTable", "addIndex", "dropIndex")

        fun parse(text: String): StorageSchema {
            val json = Json.parseObject(text)
            (json.keys - setOf("\$schema", "version", "tables", "migrations")).firstOrNull()?.let { throw SchemaException("unknown field '$it'") }
            val version = json.long("version")?.toInt()?.takeIf { it in 1..100_000 } ?: throw SchemaException("version must be a positive number")
            val tables = json.obj("tables").orEmpty().map { (name, t) ->
                if (!NAME.matches(name)) throw SchemaException("invalid table name '$name'")
                val table = t as? Map<*, *> ?: throw SchemaException("table $name must be an object")
                val columns = (table["columns"] as? Map<*, *>).orEmpty().map { (c, type) ->
                    val column = (c as? String)?.takeIf { NAME.matches(it) && it != "id" } ?: throw SchemaException("invalid column '$c' in $name")
                    column to ((type as? String)?.takeIf { it in TYPES } ?: throw SchemaException("column $name.$column needs a type: ${TYPES.joinToString()}"))
                }.toMap()
                val indexes = (table["indexes"] as? List<*>).orEmpty().map { idx ->
                    (idx as? List<*>)?.map { c -> (c as? String)?.takeIf { it in columns || it == "id" } ?: throw SchemaException("index on $name names unknown column '$c'") }
                        ?: throw SchemaException("each index of $name must be a list of columns")
                }
                name to Table(columns, indexes)
            }.toMap()
            if (tables.size > 64) throw SchemaException("more than 64 tables")
            val migrations = json.list("migrations").orEmpty().map { m ->
                val mm = m as? Map<*, *> ?: throw SchemaException("each migration must be an object")
                val v = (mm["version"] as? Long)?.toInt()?.takeIf { it in 2..version } ?: throw SchemaException("a migration needs a version from 2 to $version")
                @Suppress("UNCHECKED_CAST")
                val steps = (mm["steps"] as? List<*>).orEmpty().map { s -> (s as? Map<String, Any?>)?.takeIf { it.size == 1 && it.keys.first() in STEPS } ?: throw SchemaException("migration $v has an invalid step") }
                Migration(v, steps)
            }.sortedBy { it.version }
            if (migrations.map { it.version }.toSet().size != migrations.size) throw SchemaException("two migrations have the same version")
            return StorageSchema(version, tables, migrations)
        }
    }
}

/**
 * An add-on's own SQLite database, shaped by its [StorageSchema] and reached only through structured calls: the add-on
 * never writes SQL, so it can touch nothing but its declared tables and columns.
 */
class SchemaDatabase(file: File, private val schema: StorageSchema, maxBytes: Long = 32L shl 20) : Closeable {
    private val db: SQLiteDatabase

    init {
        file.parentFile?.mkdirs()
        db = SQLiteDatabase.openOrCreateDatabase(file, null)
        val pageSize = db.pageSize
        db.maximumSize = maxBytes.coerceAtLeast(pageSize * 16)
        try {
            migrate()
        } catch (e: Exception) {
            db.close()
            throw e
        }
    }

    val version: Int get() = db.version

    private fun migrate() {
        val current = db.version
        if (current > schema.version) throw SchemaException("the stored data is from schema ${db.version}, newer than ${schema.version}")
        if (current == schema.version) return
        db.beginTransaction()
        try {
            if (current == 0) {
                schema.tables.forEach { (name, t) -> createTable(name, t) }
            } else {
                for (m in schema.migrations.filter { it.version > current }) m.steps.forEach(::step)
            }
            check()
            db.version = schema.version
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun step(step: Map<String, Any?>) {
        val (kind, arg) = step.entries.first()
        @Suppress("UNCHECKED_CAST")
        val a = arg as? Map<String, Any?>
        fun table(value: Any?) = (value as? String)?.takeIf { StorageSchema.NAME.matches(it) } ?: throw SchemaException("$kind needs a table name")
        when (kind) {
            "createTable" -> {
                val name = table(arg)
                createTable(name, schema.tables[name] ?: throw SchemaException("createTable $name: the table is not in tables"))
            }
            "dropTable" -> db.execSQL("DROP TABLE IF EXISTS ${t(table(arg))}")
            "addColumn" -> {
                val name = table(a?.get("table"))
                val column = (a?.get("column") as? String)?.takeIf { StorageSchema.NAME.matches(it) } ?: throw SchemaException("addColumn needs a column")
                val type = (a?.get("type") as? String)?.takeIf { it in StorageSchema.TYPES } ?: throw SchemaException("addColumn $column needs a type")
                val default = a?.get("default")?.let { " DEFAULT " + literal(type, it) } ?: ""
                if (column !in columns(name)) db.execSQL("ALTER TABLE ${t(name)} ADD COLUMN ${c(column)} ${sqlType(type)}$default")
            }
            "addIndex" -> {
                val name = table(a?.get("table"))
                val columns = (a?.get("columns") as? List<*>)?.map { (it as? String)?.takeIf { s -> StorageSchema.NAME.matches(s) } ?: throw SchemaException("addIndex needs column names") }
                    ?: throw SchemaException("addIndex needs columns")
                index(name, columns)
            }
            "dropIndex" -> {
                val name = table(a?.get("table"))
                val columns = (a?.get("columns") as? List<*>)?.map { it.toString() } ?: throw SchemaException("dropIndex needs columns")
                db.execSQL("DROP INDEX IF EXISTS ${indexName(name, columns)}")
            }
        }
    }

    private fun columns(table: String): List<String> =
        db.rawQuery("PRAGMA table_info(${t(table)})", null).use { cur -> buildList { while (cur.moveToNext()) add(cur.getString(1)) } }

    private fun check() {
        for ((name, table) in schema.tables) {
            val actual = columns(name)
            if (actual.isEmpty()) throw SchemaException("table $name is missing after the migrations")
            table.columns.keys.firstOrNull { it !in actual }?.let { throw SchemaException("column $name.$it is missing after the migrations") }
        }
    }

    private fun createTable(name: String, table: StorageSchema.Table) {
        val columns = listOf("id INTEGER PRIMARY KEY AUTOINCREMENT") + table.columns.map { (c, type) -> "${c(c)} ${sqlType(type)}" }
        db.execSQL("CREATE TABLE IF NOT EXISTS ${t(name)} (${columns.joinToString()})")
        table.indexes.forEach { index(name, it) }
    }

    private fun index(table: String, columns: List<String>) =
        db.execSQL("CREATE INDEX IF NOT EXISTS ${indexName(table, columns)} ON ${t(table)} (${columns.joinToString { c(it) }})")

    fun insert(table: String, row: Map<String, Any?>): Long {
        val spec = spec(table)
        val values = ContentValues()
        row.forEach { (k, v) -> put(values, k, spec.columns[k] ?: throw SchemaException("$table has no column '$k'"), v) }
        val id = db.insertOrThrow(t(table), null, values)
        return id
    }

    fun query(table: String, options: Map<String, Any?> = emptyMap()): List<Map<String, Any?>> {
        val spec = spec(table)
        val (where, args) = where(table, spec, options["where"])
        val order = (options["orderBy"] as? String)?.let { col ->
            if (col != "id" && col !in spec.columns) throw SchemaException("$table has no column '$col'")
            c(col) + if (options["desc"] == true) " DESC" else " ASC"
        } ?: "${c("id")} ASC"
        val limit = ((options["limit"] as? Number)?.toInt() ?: 100).coerceIn(1, MAX_ROWS)
        val offset = ((options["offset"] as? Number)?.toInt() ?: 0).coerceAtLeast(0)
        val sql = "SELECT * FROM ${t(table)}$where ORDER BY $order LIMIT $limit OFFSET $offset"
        return db.rawQuery(sql, args).use { cur -> buildList { while (cur.moveToNext()) add(row(cur, spec)) } }
    }

    fun update(table: String, where: Any?, values: Map<String, Any?>): Int {
        val spec = spec(table)
        val cv = ContentValues()
        values.forEach { (k, v) -> put(cv, k, spec.columns[k] ?: throw SchemaException("$table has no column '$k'"), v) }
        if (cv.size() == 0) return 0
        val (clause, args) = where(table, spec, where)
        return db.update(t(table), cv, clause.removePrefix(" WHERE ").ifEmpty { null }, args)
    }

    fun delete(table: String, where: Any?): Int {
        val spec = spec(table)
        val (clause, args) = where(table, spec, where)
        return db.delete(t(table), clause.removePrefix(" WHERE ").ifEmpty { "1" }, args)
    }

    fun count(table: String, where: Any? = null): Long {
        val spec = spec(table)
        val (clause, args) = where(table, spec, where)
        return db.rawQuery("SELECT COUNT(*) FROM ${t(table)}$clause", args).use { it.moveToFirst(); it.getLong(0) }
    }

    override fun close() = db.close()

    private fun spec(table: String) = schema.tables[table] ?: throw SchemaException("no table '$table'")

    private fun where(table: String, spec: StorageSchema.Table, raw: Any?): Pair<String, Array<String>?> {
        if (raw == null) return "" to null
        val m = raw as? Map<*, *> ?: throw SchemaException("where must be an object")
        val parts = mutableListOf<String>()
        val args = mutableListOf<String>()
        for ((k, v) in m) {
            val col = k as? String ?: throw SchemaException("where keys must be column names")
            val type = if (col == "id") "integer" else spec.columns[col] ?: throw SchemaException("$table has no column '$col'")
            val conditions: Map<*, *> = v as? Map<*, *> ?: mapOf("=" to v)
            for ((op, value) in conditions) {
                when (op) {
                    "=", "!=", "<", "<=", ">", ">=" -> if (value == null) {
                        if (op != "=" && op != "!=") throw SchemaException("only = and != compare with null")
                        parts += "${c(col)} IS ${if (op == "=") "" else "NOT "}NULL"
                    } else {
                        parts += "${c(col)} $op ?"
                        args += arg(type, value)
                    }
                    "like" -> { parts += "${c(col)} LIKE ? ESCAPE '\\'"; args += value.toString() }
                    "in" -> {
                        val list = value as? List<*> ?: throw SchemaException("in needs a list")
                        if (list.isEmpty()) parts += "0" else {
                            parts += "${c(col)} IN (${list.joinToString { "?" }})"
                            list.forEach { args += arg(type, it) }
                        }
                    }
                    else -> throw SchemaException("unknown comparison '$op'")
                }
            }
        }
        return (if (parts.isEmpty()) "" else " WHERE " + parts.joinToString(" AND ")) to args.toTypedArray().takeIf { it.isNotEmpty() }
    }

    private fun arg(type: String, value: Any?): String = when (type) {
        "boolean" -> if (value == true) "1" else "0"
        "json" -> Json.encode(value)
        else -> value.toString()
    }

    private fun put(cv: ContentValues, column: String, type: String, value: Any?) {
        val key = c(column).trim('"')
        when {
            value == null -> cv.putNull(key)
            type == "integer" -> cv.put(key, (value as? Number)?.toLong() ?: throw SchemaException("$column takes a whole number"))
            type == "real" -> cv.put(key, (value as? Number)?.toDouble() ?: throw SchemaException("$column takes a number"))
            type == "boolean" -> cv.put(key, if (value as? Boolean ?: throw SchemaException("$column takes true or false")) 1L else 0L)
            type == "json" -> cv.put(key, Json.encode(Json.normalize(value)))
            else -> cv.put(key, value as? String ?: throw SchemaException("$column takes text"))
        }
    }

    private fun row(cur: Cursor, spec: StorageSchema.Table): Map<String, Any?> = buildMap {
        put("id", cur.getLong(cur.getColumnIndexOrThrow("id")))
        for ((name, type) in spec.columns) {
            val i = cur.getColumnIndex(c(name).trim('"'))
            if (i < 0 || cur.isNull(i)) { put(name, null); continue }
            put(name, when (type) {
                "integer" -> cur.getLong(i)
                "real" -> cur.getDouble(i)
                "boolean" -> cur.getLong(i) != 0L
                "json" -> Json.parse(cur.getString(i))
                else -> cur.getString(i)
            })
        }
    }

    private fun literal(type: String, value: Any?): String = when {
        value == null -> "NULL"
        type == "boolean" -> if (value == true) "1" else "0"
        value is Number && (type == "integer" || type == "real") -> value.toString()
        else -> "'" + (if (type == "json") Json.encode(value) else value.toString()).replace("'", "''") + "'"
    }

    companion object {
        const val MAX_ROWS = 10_000
        private fun t(name: String) = "\"t_$name\""
        private fun c(name: String) = "\"$name\""
        private fun indexName(table: String, columns: List<String>) = "\"i_${table}_${columns.joinToString("_")}\""
        private fun sqlType(type: String) = when (type) {
            "integer", "boolean" -> "INTEGER"
            "real" -> "REAL"
            else -> "TEXT"
        }
    }
}
