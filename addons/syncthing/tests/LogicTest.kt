import com.droiddeck.addon.obj
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LogicTest {
    private val roots = listOf("/data/launcher", "/storage/emulated/0/Android/data/launcher")
    private val guard = Guard("/storage/emulated/0/Android/data/launcher/files/Sync", roots, listOf("/data/launcher/files/addons")) { p ->
        when {
            p.contains("/broken") -> null
            p.startsWith("/data/launcher/link") -> OUTSIDE + p.removePrefix("/data/launcher/link")
            else -> p.trimEnd('/')
        }
    }

    @Test
    fun theGuardAllowsOnlyTheLaunchersStorageAndNeverTheAddons() {
        assertTrue(guard.allows(INSIDE))
        assertTrue(guard.allows("/data/launcher/files/container/home/saves"))
        assertTrue(guard.allows("~"))
        assertTrue(guard.allows(" ~/Saves "))
        assertFalse(guard.allows(OUTSIDE))
        assertFalse(guard.allows("/data/launcher/files/addons/data/syncthing/files/syncthing"))
        assertFalse(guard.allows("/data/launcher/files"), "a folder that holds the add-ons' own")
        assertFalse(guard.allows("/data/launcher"))
        assertFalse(guard.allows("/data/launcherx"))
        assertFalse(guard.allows("Saves"))
        assertFalse(guard.allows(""))
        assertFalse(guard.allows("/data/launcher/link"), "a link is judged by its target")
        assertFalse(guard.allows("/data/launcher/broken"))
    }

    @Test
    fun foldersDevicesAndOffersAreReadFromTheApi() {
        val names = Parse.deviceNames(listOf(obj("deviceID" to ME, "name" to "Deck"), obj("deviceID" to PEER, "name" to ""), obj("name" to "x")), ME)
        assertEquals(mapOf(PEER to "PEERPEE"), names)
        val folder = Parse.folder(
            obj("id" to "f", "label" to "", "path" to INSIDE, "paused" to false, "devices" to arrayOf(obj("deviceID" to PEER), obj("deviceID" to "gone"))),
            obj("state" to "syncing", "globalBytes" to 1000, "needBytes" to 999.5, "errors" to 1, "pullErrors" to 2),
            false, names,
        )
        assertEquals("f", folder.label)
        assertEquals(listOf("PEERPEE"), folder.sharedWith)
        assertEquals(3, folder.errors)
        assertTrue(folder.syncing)
        assertTrue(folder.outOfSync)
        assertEquals(0, folder.percent)
        val blocked = Parse.folder(obj("id" to "b", "path" to OUTSIDE), null, true, names)
        assertTrue(blocked.paused)
        assertFalse(blocked.syncing)
        assertFalse(blocked.outOfSync)

        val offers = Parse.pendingFolders(obj("abc" to obj("offeredBy" to obj(PEER to obj("label" to "Saves"), "OTHERDEVICE" to obj()))), names)
        assertEquals(listOf("Saves" to "PEERPEE", "abc" to "OTHERDE"), offers.map { it.label to it.offeredBy })
        assertEquals(listOf("Phone", "NEWDEVI"), Parse.pendingDevices(obj("PHONEID" to obj("name" to "Phone"), "NEWDEVICE" to obj())))
        assertEquals(listOf<String>(), Parse.pendingDevices(null))
    }

    @Test
    fun syncthingsTimesAreRead() {
        assertEquals(1797757200123.0, Parse.time("2026-12-20T10:00:00.1234567+01:00"))
        assertEquals(1797757200000.0, Parse.time("2026-12-20T09:00:00Z"))
        assertEquals(1797757200500.0, Parse.time("2026-12-20T09:00:00.5Z"))
        assertNull(Parse.time("1970-01-01T00:00:00Z"))
        assertNull(Parse.time(""))
        assertNull(Parse.time("soon"))
    }

    @Test
    fun aSnapshotSumsWhatSyncs() {
        val syncing = Folder("a", "a", INSIDE, false, false, "syncing", 1000.0, 400.0, 0, emptyList())
        val idle = Folder("b", "b", INSIDE, false, false, "idle", 500.0, 0.0, 0, emptyList())
        val snap = Snapshot(ME, listOf(syncing, idle), emptyList(), emptyList(), emptyList(), 0.0, 0.0)
        assertTrue(snap.syncing)
        assertFalse(snap.needsAttention)
        assertEquals(400.0, snap.needBytes)
        assertEquals(60, snap.percent)
        assertEquals(99, percentOf(1000.0, 1.0))
        assertTrue(Snapshot(ME, emptyList(), emptyList(), emptyList(), listOf("Phone"), 0.0, 0.0).needsAttention)
    }

    @Test
    fun textIsFormatted() {
        assertEquals("size_b(0)", size(0.0))
        assertEquals("size_b(999)", size(999.0))
        assertEquals("size_kb(1.0)", size(1000.0))
        assertEquals("size_mb(2.5)", size(2_500_000.0))
        assertEquals("size_mb(25)", size(25_000_000.0))
        assertEquals("size_gb(1.0)", size(999_999_999.0))
        assertEquals("rate(size_kb(1.5))", rate(1500.0))
        assertEquals("ago_now", ago(0.0, 30_000.0))
        assertEquals("ago_minutes(5)", ago(0.0, 300_000.0))
        assertEquals("ago_hours(2)", ago(0.0, 7_300_000.0))
        assertEquals("ago_days(3)", ago(0.0, 3 * 86_400_000.0 + 1))
        assertEquals("MEMEMEM-…-GGGGGGG", shortId(ME))
        assertEquals("short", shortId("short"))
        assertEquals("ZHJvaWRkZWNrOnB3", base64("droiddeck:pw"))
        assertEquals("YQ==", base64("a"))
        assertEquals("YWI=", base64("ab"))
        assertEquals("w6Q=", base64("ä"))
    }
}
