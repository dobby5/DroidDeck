// Notes kept in the add-on's own database table (storage/schema.json).
import com.droiddeck.addon.app
import com.droiddeck.addon.eq
import kotlin.js.Date

object Notes {
    private val table = Tables.notes

    fun all(): Array<NotesRow> = app.db.query(table, orderBy = table.created, desc = true, limit = 200)

    fun get(id: Int): NotesRow? = app.db.query(table, where = table.id eq id, limit = 1).firstOrNull()

    fun add(text: String): Int = app.db.insert(table) {
        this.text = text.take(200)
        created = Date.now()
    }

    fun remove(id: Int): Int = app.db.delete(table, table.id eq id)
}
