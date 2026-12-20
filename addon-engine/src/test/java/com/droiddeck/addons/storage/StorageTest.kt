package com.droiddeck.addons.storage

import com.droiddeck.addons.events.EventBus
import com.droiddeck.addons.state.StateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StorageTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun keyValueDataPersistsWithinItsQuota() {
        val file = File(tmp.root, "kv.json")
        KeyValueStore(file).apply { set("count", 3); set("list", listOf(1, "a")) }
        val again = KeyValueStore(file)
        assertEquals(3L, again.get("count"))
        assertEquals(listOf(1L, "a"), again.get("list"))
        again.remove("count")
        assertEquals(listOf("list"), KeyValueStore(file).keys())
        try { KeyValueStore(file, quotaBytes = 50).set("big", "x".repeat(100)); fail() } catch (e: QuotaException) { }
    }

    @Test fun theFileSandboxKeepsToItsFolder() {
        val box = FileSandbox(tmp.newFolder("data"), quotaBytes = 100)
        box.write("notes/a.txt", "hello")
        box.append("notes/a.txt", " world")
        assertEquals("hello world", box.read("notes/a.txt"))
        box.write("notes/a.txt", "replaced")
        assertEquals("replaced", box.read("notes/a.txt"))
        assertEquals(listOf("a.txt"), box.list("notes").map { it["name"] })
        for (bad in listOf("../escape.txt", "/etc/passwd", "a/../../b")) {
            try { box.write(bad, "x"); fail("wrote $bad") } catch (e: IOException) { }
        }
        try { box.write("big.txt", "x".repeat(200)); fail() } catch (e: QuotaException) { }
        assertTrue(box.delete("notes"))
        assertFalse(box.exists("notes/a.txt"))
    }

    private val v1 = """{"version": 1, "tables": {"notes": {"columns": {"text": "text", "created": "integer"}, "indexes": [["created"]]}}}"""
    private val v2 = """{"version": 2,
        "tables": {"notes": {"columns": {"text": "text", "created": "integer", "done": "boolean", "meta": "json"}}, "tags": {"columns": {"name": "text"}}},
        "migrations": [{"version": 2, "steps": [
            {"addColumn": {"table": "notes", "column": "done", "type": "boolean", "default": false}},
            {"addColumn": {"table": "notes", "column": "meta", "type": "json"}},
            {"createTable": "tags"}]}]}"""

    @Test fun theDatabaseCreatesQueriesAndMigrates() {
        val file = File(tmp.root, "db.sqlite")
        SchemaDatabase(file, StorageSchema.parse(v1)).use { db ->
            db.insert("notes", mapOf("text" to "first", "created" to 1))
            db.insert("notes", mapOf("text" to "second", "created" to 2))
            assertEquals(1L, db.count("notes", mapOf("created" to mapOf(">" to 1))))
        }
        SchemaDatabase(file, StorageSchema.parse(v2)).use { db ->
            assertEquals(2, db.version)
            val rows = db.query("notes", mapOf("orderBy" to "created", "desc" to true))
            assertEquals(listOf("second", "first"), rows.map { it["text"] })
            assertEquals(false, rows[0]["done"])
            db.update("notes", mapOf("text" to "first"), mapOf("done" to true, "meta" to mapOf("tags" to listOf("x"))))
            val done = db.query("notes", mapOf("where" to mapOf("done" to true)))
            assertEquals(mapOf("tags" to listOf("x")), done.single()["meta"])
            assertEquals(1L, db.insert("tags", mapOf("name" to "x")))
            assertEquals(1, db.delete("notes", mapOf("text" to mapOf("in" to listOf("second")))))
            assertEquals(1L, db.count("notes"))
        }
    }

    @Test fun theDatabaseRefusesUnknownNamesAndOlderSchemas() {
        val file = File(tmp.root, "db2.sqlite")
        SchemaDatabase(file, StorageSchema.parse(v2)).use { db ->
            for (bad in listOf<() -> Unit>(
                { db.insert("notes", mapOf("text\"; DROP TABLE t_notes; --" to "x")) },
                { db.insert("sqlite_master", mapOf("x" to 1)) },
                { db.query("notes", mapOf("orderBy" to "created; DROP")) },
                { db.query("notes", mapOf("where" to mapOf("text" to mapOf("glob" to "*")))) },
                { db.insert("notes", mapOf("created" to "not a number")) },
            )) try { bad(); fail("accepted a bad call") } catch (e: SchemaException) { }
            assertEquals(0L, db.count("notes"))
        }
        try { SchemaDatabase(file, StorageSchema.parse(v1)); fail("opened newer data with an older schema") } catch (e: SchemaException) { }
    }

    @Test fun stateWritesReplaceTheTree() {
        val state = StateStore()
        state.set(listOf("user", "name"), "Deck")
        state.update(mapOf("count" to 1))
        assertEquals(mapOf("user" to mapOf("name" to "Deck"), "count" to 1L), state.root)
        state.set(listOf("user", "name"), null)
        assertEquals(emptyMap<String, Any?>(), state.get(listOf("user")))
    }

    @Test fun eventsReachOnlyCurrentSubscribers() {
        val bus = EventBus()
        val seen = mutableListOf<String>()
        bus.subscribe("a", EventBus.FOREGROUND) { seen += "a:${it.payload}" }
        val off = bus.subscribe("b", EventBus.FOREGROUND) { seen += "b:${it.payload}" }
        bus.subscribe("a", "other:changed") { throw IllegalStateException("a broken handler") }
        bus.publish(EventBus.FOREGROUND, true)
        off()
        bus.publish(EventBus.FOREGROUND, false)
        bus.publish("other:changed")
        bus.removeOwner("a")
        bus.publish(EventBus.FOREGROUND, true)
        assertEquals(listOf("a:true", "b:true", "a:false"), seen)
        assertEquals(0, bus.count("a"))
    }
}
