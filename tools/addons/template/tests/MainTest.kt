import com.droiddeck.addon.app
import kotlin.test.Test
import kotlin.test.assertEquals

class MainTest {
    @Test
    fun addCountsAndKeepsTheCount() {
        onLoad()
        add()
        add()
        assertEquals(2, app.state.get<Int>("count"))
        assertEquals(2, app.storage.get<Int>("count"))
    }
}
