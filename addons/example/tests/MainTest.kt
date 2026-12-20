import com.droiddeck.addon.app
import com.droiddeck.addon.obj
import com.droiddeck.addon.testing
import kotlin.test.Test
import kotlin.test.assertEquals

class MainTest {
    @Test
    fun pressesCountAndSurviveAReload() {
        onLoad()
        press()
        press()
        assertEquals(2, app.state.get<Int>("count"))
        onLoad()
        assertEquals(2, app.state.get<Int>("count"))
        reset()
        assertEquals(0, app.storage.get<Int>("count"))
    }

    @Test
    fun theTenthPressNotifiesWhenAllowed() {
        val shown = mutableListOf<String>()
        testing.stub("notify.show") { args ->
            shown += args[0].text as String
            true
        }
        repeat(10) { press() }
        assertEquals(listOf("count(10)"), shown)
    }

    @Test
    fun notesAreAddedOpenedAndDeleted() {
        onLoad()
        addNote()
        assertEquals(0, app.db.count(Tables.notes))
        app.state.set("draft", "Buy milk")
        addNote()
        val list = app.state.get<Array<NotesRow>>("notes").orEmpty()
        assertEquals(listOf("Buy milk"), list.map { it.text })
        assertEquals("", app.state.get<String>("draft"))
        val action = obj("id" to list[0].id).unsafeCast<NoteAction>()
        openNote(action)
        assertEquals("Buy milk", app.state.get<NotesRow>("note")?.text)
        deleteNote(action)
        assertEquals(0, app.state.get<Array<NotesRow>>("notes")?.size)
    }

    @Test
    fun enablingGreetsByTheNameSetting() {
        onEnable()
        assertEquals(listOf("I greeting DroidDeck"), testing.log())
    }
}
