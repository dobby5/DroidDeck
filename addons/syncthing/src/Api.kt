import com.droiddeck.addon.app
import com.droiddeck.addon.await
import com.droiddeck.addon.obj

external fun encodeURIComponent(value: String): String

class ApiError(val status: Int, text: String) : Exception("HTTP $status: $text")

/** Syncthing's REST API on its GUI socket. */
class Api(val socket: String, val key: String) {
    suspend fun ping(): Boolean = try {
        str(get("/rest/system/ping"), "ping") == "pong"
    } catch (e: Throwable) {
        false
    }

    suspend fun myId(): String = str(get("/rest/system/status"), "myID") ?: throw ApiError(200, "no myID in the status")
    suspend fun folders(): List<dynamic> = records(get("/rest/config/folders"))
    suspend fun devices(): List<dynamic> = records(get("/rest/config/devices"))
    suspend fun folderStatus(id: String): dynamic = get("/rest/db/status?folder=${encodeURIComponent(id)}")
    suspend fun connections(): dynamic = get("/rest/system/connections")
    suspend fun deviceStats(): dynamic = get("/rest/stats/device")
    suspend fun pendingDevices(): dynamic = get("/rest/cluster/pending/devices")
    suspend fun pendingFolders(): dynamic = get("/rest/cluster/pending/folders")
    suspend fun defaultFolder(): dynamic = get("/rest/config/defaults/folder")

    suspend fun addFolder(folder: dynamic) = send("POST", "/rest/config/folders", folder)
    suspend fun pauseFolder(id: String) = send("PATCH", "/rest/config/folders/${encodeURIComponent(id)}", obj("paused" to true))
    suspend fun removeFolder(id: String) = send("DELETE", "/rest/config/folders/${encodeURIComponent(id)}", null)
    suspend fun pauseAll() = send("POST", "/rest/system/pause", null)
    suspend fun resumeAll() = send("POST", "/rest/system/resume", null)
    suspend fun setApiKey(key: String) = send("PATCH", "/rest/config/gui", obj("apiKey" to key))
    suspend fun shutdown() = send("POST", "/rest/system/shutdown", null)

    /** Waits up to [seconds] for Syncthing to save its config; returns the last event's id and whether one came. */
    suspend fun configSaved(since: Int, seconds: Int): Pair<Int, Boolean> {
        val body = request("GET", "/rest/events?events=ConfigSaved&since=$since&timeout=$seconds", null, (seconds + 10) * 1000)
        val events = records(JSON.parse(body))
        if (events.isEmpty()) return since to false
        return num(events.last(), "id").toInt() to true
    }

    private suspend fun get(path: String): dynamic = JSON.parse(request("GET", path, null, TIMEOUT))

    private suspend fun send(method: String, path: String, body: dynamic) {
        request(method, path, if (body == null) null else JSON.stringify(body), TIMEOUT)
    }

    private suspend fun request(method: String, path: String, body: String?, timeout: Int): String {
        val headers = if (body == null) mapOf("X-API-Key" to key) else mapOf("X-API-Key" to key, "Content-Type" to "application/json")
        val r = app.process.request(socket, path, method, headers, body, timeout).await()
        if (r.status !in 200..299) throw ApiError(r.status, r.body.take(200))
        return r.body
    }

    companion object {
        const val TIMEOUT = 5_000
    }
}
