import com.droiddeck.addon.DownloadStatus
import com.droiddeck.addon.GamePage
import com.droiddeck.addon.app
import com.droiddeck.addon.obj
import com.droiddeck.addon.promise
import com.droiddeck.addon.testing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StateTest {
    private class Request(val url: String, val headers: dynamic)

    /** Serves the fixtures as the three feeds, through the shape each request names; a known ETag gets a 304. */
    private fun serve(): List<Request> {
        val requests = ArrayList<Request>()
        val docs = mapOf(
            Catalog.RECOMPA.url to Fixtures.recompa, Catalog.DECOMP_BUDDY.url to Fixtures.buddyCatalog, Catalog.DECOMP_BUDDY_PLANS.url to Fixtures.buddyPlans,
        )
        testing.stub("net.request") { args ->
            val r = args[0]
            val url: String = r.url
            val headers: dynamic = if (r.headers != null) r.headers else obj()
            requests += Request(url, headers)
            val etag = "\"${url.length}\""
            if (headers["If-None-Match"] == etag) {
                obj("ok" to false, "status" to 304, "headers" to obj(), "body" to "", "url" to url, "json" to null)
            } else {
                obj("ok" to true, "status" to 200, "headers" to obj("etag" to etag), "body" to "", "url" to url, "json" to testing.shape(docs[url], r.json))
            }
        }
        return requests
    }

    private fun library() {
        testing.stub("library.games") {
            listOf(
                obj("store" to "steam", "id" to "200940", "title" to "Sonic CD", "installed" to true, "folder" to "/storage/emulated/0/Steam/Sonic CD", "size" to 10),
                obj("store" to "gog", "id" to "7", "title" to "Diablo", "installed" to false, "size" to 0),
            )
        }
        testing.stub("packages.info") { emptyList<Any>() }
    }

    @Test
    fun aRefreshReadsTheFeedsMatchesTheLibraryAndListsThePorts() = promise {
        serve()
        library()
        State.refresh(true)
        assertEquals(listOf("sonic-cd", "balatro", "db:devx"), State.ports.map { it.id })
        assertEquals(How.EXACT, State.found.getValue("sonic-cd")[0].how)
        assertEquals("gog", State.found.getValue("db:devx")[0].copy.store)
        val l = View.list(ListState())
        assertEquals(listOf("sonic-cd", "db:devx", "balatro"), l.shown.map { it.id })
        assertEquals("state_found", l.shown[0].badge)
        assertEquals("Steam", l.shown[0].store)
        assertEquals(listOf(3, 2, 0, 0), listOf(l.counts.all, l.counts.yours, l.counts.installed, l.counts.updates))
    }

    @Test
    fun theListFollowsTheFilterAndTheCatalogItKeepsBetweenDraws() = promise {
        serve()
        library()
        State.refresh(true)
        val v = ListState()
        assertEquals(3, View.list(v).count)
        v.filter = Filter.YOURS
        assertEquals(listOf("sonic-cd", "db:devx"), View.list(v).shown.map { it.id })
        State.ports = State.ports.filter { it.id != "sonic-cd" }
        assertEquals(listOf("db:devx"), View.list(v).shown.map { it.id })
        assertEquals(1, View.list(v).counts.yours)
    }

    @Test
    fun anUnchangedCatalogIsRevalidatedWithItsEtagAndNotReadAgain() = promise {
        val requests = serve()
        library()
        State.refresh(true)
        val written = app.files.read("ports.json")
        State.refresh(true)
        assertEquals(6, requests.size)
        assertTrue(requests.drop(3).all { it.headers["If-None-Match"] != null })
        assertEquals(written, app.files.read("ports.json"))
        assertEquals(3, State.ports.size)
    }

    @Test
    fun feedsReadWithinSixHoursAreNotAskedAgain() = promise {
        val requests = serve()
        library()
        State.refresh(true)
        State.refresh(false)
        assertEquals(3, requests.size)
    }

    @Test
    fun aGamesPageGetsAButtonForItsPort() = promise {
        serve()
        library()
        State.refresh(true)
        val actions = gamePage(obj("store" to "steam", "id" to "200940", "title" to "Sonic CD", "steamAppId" to 200940).unsafeCast<GamePage>())
        assertEquals(1, actions.size)
        assertEquals("library_button_state(state_found)", actions[0].label)
        assertEquals("ui/port.json", actions[0].screen)
        assertEquals("sonic-cd", actions[0].params.id)
        assertEquals(0, gamePage(obj("store" to "steam", "id" to "1", "title" to "Something else", "steamAppId" to 1).unsafeCast<GamePage>()).size)
    }

    @Test
    fun anInstalledPortSignedByItsAuthorIsPlacedByItsHash() = promise {
        serve()
        library()
        testing.stub("packages.info") { args ->
            val names = args[0].unsafeCast<Array<String>>()
            if ("org.rems.soniccd" in names) {
                listOf(obj(
                    "name" to "org.rems.soniccd", "versionName" to "1.3.2", "versionCode" to 5, "updatedAt" to 1, "signers" to listOf("cc"),
                    "targetSdk" to 34, "permissions" to emptyList<String>(), "granted" to emptyList<String>(), "launchable" to true,
                ))
            } else {
                emptyList<Any>()
            }
        }
        testing.stub("packages.digest") { null }
        State.refresh(true)
        assertEquals(Trust.OK, State.firstInstalled("sonic-cd")?.trust)
        assertNull(State.firstInstalled("sonic-cd")?.tag)
        // An install the add-on did not make is placed by its APK's hash when no version name matches.
        testing.stub("packages.digest") { "AB" }
        State.refreshInstalled()
        assertEquals("1.3.3", State.firstInstalled("sonic-cd")?.tag)
        assertNull(State.update(State.ports[0]))
    }

    @Test
    fun theDetailPageListsWhatThePortStillNeeds() = promise {
        serve()
        library()
        testing.stub("library.steamPlan") { obj("downloadBytes" to 0, "installBytes" to 0, "buildId" to 0, "branches" to emptyList<Any>(), "error" to null) }
        testing.stub("folders.size") { 2048 }
        testing.stub("folders.stat") { null }
        State.refresh(true)
        val d = View.detail("sonic-cd")
        assertNotNull(d)
        assertEquals(listOf("port-check-app", "port-check-files"), d.steps.map { it.tag })
        assertEquals("warn", d.steps[1].state)
        assertTrue(d.actions.install.has)
        assertEquals(listOf("from", "how", "to"), d.files[0].rows.map { it.label })
    }

    @Test
    fun aPageReadsEveryJobFromOneListOfTheQueue() {
        var lists = 0
        testing.stub("downloads.list") {
            lists++
            listOf(obj("key" to State.jobKey(JobKind.APK, "sonic-cd"), "state" to "running"))
        }
        testing.stub("downloads.status") { throw IllegalStateException("asked for one job") }
        val seen: List<DownloadStatus?> = State.withJobs {
            listOf(State.active(JobKind.APK, "sonic-cd"), State.active(JobKind.DATA, "sonic-cd"), State.withJobs { State.job(JobKind.APK, "sonic-cd") })
        }
        assertEquals(listOf("running", null, "running"), seen.map { it?.state })
        assertEquals(1, lists)
    }
}
