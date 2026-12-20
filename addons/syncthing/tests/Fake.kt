import com.droiddeck.addon.app
import com.droiddeck.addon.obj
import com.droiddeck.addon.testing
import kotlin.js.Date
import kotlin.js.Promise
import kotlin.test.fail

const val ME = "MEMEMEM-AAAAAAA-BBBBBBB-CCCCCCC-DDDDDDD-EEEEEEE-FFFFFFF-GGGGGGG"
const val PEER = "PEERPEE-1111111-2222222-3333333-4444444-5555555-6666666-7777777"
const val INSIDE = "/storage/emulated/0/Android/data/launcher/files/Sync/Saves"
const val OUTSIDE = "/storage/emulated/0/DCIM"

/** What `syncthing generate` writes, trimmed to what the add-on reads and changes. */
val GENERATED = """
<configuration version="37">
    <folder id="inside" label="Saves" path="$INSIDE" type="sendreceive">
        <device id="$PEER"></device>
        <paused>false</paused>
    </folder>
    <folder id="outside" label="Camera" path="$OUTSIDE" type="sendreceive">
        <paused>false</paused>
    </folder>
    <device id="$PEER" name="Laptop" compression="metadata">
        <address>dynamic</address>
        <paused>false</paused>
    </device>
    <!-- the web UI -->
    <gui enabled="true" tls="true" debugging="false">
        <address>127.0.0.1:8384</address>
        <user>droiddeck</user>
        <password>${'$'}2a${'$'}10${'$'}abc</password>
        <apikey>ABCDEFGHIJKLMNOP1234</apikey>
        <theme>default</theme>
    </gui>
    <options>
        <listenAddress>default</listenAddress>
        <urAccepted>0</urAccepted>
    </options>
    <defaults>
        <folder id="" label="" path="~" type="sendreceive"></folder>
    </defaults>
</configuration>
""".trimIndent()

/** Syncthing behind the stubbed host functions: its REST API on the socket, and the program's start and end. */
class Fake(private val program: Boolean = true) {
    val requests = ArrayList<String>()
    val bodies = HashMap<String, String>()
    val starts = ArrayList<dynamic>()
    val runs = ArrayList<dynamic>()
    val removed = ArrayList<String>()
    var devicesPaused = false
    val pausedFolders = HashSet<String>()
    val added = ArrayList<dynamic>()
    private var handles = 0

    /** The handle of the program started last. */
    var handle: String? = null

    fun install(): Fake {
        testing.stub("process.has") { program }
        testing.stub("launcher.runtime") { true }
        testing.stub("process.run") { args ->
            runs.add(args)
            app.files.write(Sync.CONFIG, GENERATED)
            obj("code" to 0, "output" to "", "timedOut" to false)
        }
        testing.stub("process.freePort") { args -> args[0].from }
        testing.stub("process.start") { args ->
            starts.add(args)
            "syncthing:${++handles}x${Date.now()}".also { handle = it }
        }
        testing.stub("process.wait") { 0 }
        testing.stub("process.stop") { 0 }
        testing.stub("process.remove") { args ->
            removed += args[0].unsafeCast<String>()
            true
        }
        testing.stub("process.request") { args -> answer(args[1].method.unsafeCast<String>(), args[1].path.unsafeCast<String>(), args[1].body) }
        return this
    }

    private fun ok(body: Any?): dynamic = obj("status" to 200, "headers" to obj(), "body" to JSON.stringify(body))

    private fun answer(method: String, path: String, body: dynamic): Any? {
        requests += "$method $path"
        if (body != null) bodies["$method $path"] = body.unsafeCast<String>()
        return when {
            path == "/rest/system/ping" -> ok(obj("ping" to "pong"))
            path == "/rest/system/status" -> ok(obj("myID" to ME))
            path == "/rest/config/folders" && method == "GET" -> ok(
                arrayOf(
                    obj("id" to "inside", "label" to "Saves", "path" to INSIDE, "paused" to ("inside" in pausedFolders), "devices" to arrayOf(obj("deviceID" to PEER))),
                    obj("id" to "outside", "label" to "", "path" to OUTSIDE, "paused" to ("outside" in pausedFolders), "devices" to arrayOf<Any>()),
                ),
            )
            path == "/rest/config/folders" && method == "POST" -> {
                added.add(JSON.parse<dynamic>(body.unsafeCast<String>()))
                ok(null)
            }
            path.startsWith("/rest/config/folders/") && method == "PATCH" -> {
                pausedFolders += path.removePrefix("/rest/config/folders/")
                ok(null)
            }
            path == "/rest/config/devices" -> ok(
                arrayOf(obj("deviceID" to ME, "name" to "Deck"), obj("deviceID" to PEER, "name" to "Laptop", "paused" to devicesPaused)),
            )
            path.startsWith("/rest/db/status") -> ok(obj("state" to "syncing", "globalBytes" to 1000, "needBytes" to 250, "errors" to 0))
            path == "/rest/system/connections" -> ok(
                obj(
                    "total" to obj("inBytesTotal" to 5000, "outBytesTotal" to 100),
                    "connections" to obj(PEER to obj("connected" to true, "address" to "tcp://192.168.1.20:22000")),
                ),
            )
            path == "/rest/stats/device" -> ok(obj(PEER to obj("lastSeen" to "2026-12-20T10:00:00.1234567+01:00")))
            path == "/rest/cluster/pending/devices" -> ok(obj())
            path == "/rest/cluster/pending/folders" -> ok(obj("abcde-12345" to obj("offeredBy" to obj(PEER to obj("label" to "Screenshots")))))
            path == "/rest/config/defaults/folder" -> ok(obj("id" to "", "label" to "", "path" to "~", "type" to "sendreceive", "devices" to arrayOf<Any>()))
            path == "/rest/system/pause" -> {
                devicesPaused = true
                ok(null)
            }
            path == "/rest/system/resume" -> {
                devicesPaused = false
                ok(null)
            }
            path == "/rest/system/shutdown" -> ok(obj("ok" to "shutting down"))
            path == "/rest/config/gui" -> ok(null)
            path.startsWith("/rest/events") -> Promise<dynamic> { resolve, _ -> app.tasks.after(300) { resolve(ok(arrayOf<Any>())) } }
            else -> obj("status" to 404, "headers" to obj(), "body" to "no $path")
        }
    }
}

suspend fun until(what: String, timeout: Int = 8_000, condition: () -> Boolean) {
    val end = Date.now() + timeout
    while (!condition()) {
        if (Date.now() > end) fail("timed out waiting for $what; log: ${testing.log().takeLast(6)}")
        sleep(20)
    }
}

/** Turns Syncthing off and waits until it stopped, so the next test starts from nothing. */
suspend fun off() {
    Sync.setEnabled(false)
    until("the stop") { Sync.phase == Sync.Phase.OFF }
}
