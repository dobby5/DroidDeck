package com.droiddeck.addons.store

import com.droiddeck.addons.format.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val index = """
        { "format": 1, "name": { "en": "Examples", "de": "Beispiele" },
          "addons": [
            { "id": "com.example.counter", "name": "Counter", "description": { "en": "Counts", "de": "Zählt" },
              "author": "Someone", "categories": ["tools", "Bad Category"], "homepage": "http://insecure.example",
              "releases": [
                { "version": "1.0.0", "url": "counter-1.0.0.dlc", "sha256": "${"a".repeat(64)}", "size": 10 },
                { "version": "2.0.0", "url": "/packs/counter-2.0.0.dlc", "sha256": "${"B".repeat(64)}", "apiVersion": 99 },
                { "version": "1.5.0", "url": "https://cdn.example/counter-1.5.0.dlc", "sha256": "${"c".repeat(64)}",
                  "minAppVersion": "0.9", "changelog": "Faster" },
                { "version": "1.6.0", "url": "http://cdn.example/counter.dlc", "sha256": "${"d".repeat(64)}" },
                { "version": "oops", "url": "x.dlc", "sha256": "${"e".repeat(64)}" }
              ] },
            { "id": "Bad Id", "name": "Broken", "releases": [] },
            { "id": "com.example.empty", "name": "Empty", "releases": [{ "version": "1.0", "url": "x.dlc", "sha256": "short" }] }
          ] }
    """.trimIndent()

    @Test fun indexesKeepSoundEntriesAndResolveUrls() {
        val repo = Repository.parse("https://addons.example/stable/index.json", index)
        assertEquals("Beispiele", repo.name.get(listOf("de-DE")))
        assertEquals("Examples", repo.name.get(listOf("fr")))
        val listing = repo.addons.single()
        assertEquals("com.example.counter", listing.id)
        assertEquals("Zählt", listing.description.get(listOf("de")))
        assertEquals("Counter", listing.name.get(listOf("de")))
        assertEquals(listOf("tools"), listing.categories)
        assertNull(listing.homepage)
        assertEquals(listOf("2.0.0", "1.5.0", "1.0.0"), listing.releases.map { it.version.toString() })
        assertEquals("https://addons.example/packs/counter-2.0.0.dlc", listing.releases[0].url)
        assertEquals("b".repeat(64), listing.releases[0].sha256)
        assertEquals("https://addons.example/stable/counter-1.0.0.dlc", listing.releases[2].url)
        assertEquals(10L, listing.releases[2].size)
        assertEquals("Faster", listing.releases[1].changelog.get(listOf("en")))
    }

    @Test fun indexesThatAreNotSoundAreRefused() {
        val message = { url: String, text: String -> assertThrows(StoreException::class.java) { Repository.parse(url, text) }.message }
        assertEquals("a repository needs an https URL", message("http://addons.example/index.json", index))
        assertEquals("a repository needs an https URL", message("https://user@addons.example/index.json", index))
        assertEquals("the index has an unknown format", message("https://addons.example/", """{"format":2,"addons":[]}"""))
        assertEquals("the index lists no add-ons", message("https://addons.example/", """{"format":1}"""))
        assertTrue(message("https://addons.example/", "[]")!!.startsWith("the index is not a JSON object"))
        val many = (1..Repository.MAX_ADDONS + 1).joinToString(",") { "{}" }
        assertEquals("the index lists more than 1000 add-ons", message("https://addons.example/", """{"format":1,"addons":[$many]}"""))
    }

    @Test fun offersPickTheNewestReleaseThisAppRuns() {
        val repo = Repository.parse("https://addons.example/index.json", index)
        val fresh = Store.offers(listOf(repo), emptyMap(), Version.of("1.0")).single()
        assertEquals("1.5.0", fresh.release.version.toString())
        assertFalse(fresh.update)
        assertFalse(fresh.current)
        assertEquals("1.0.0", Store.offers(listOf(repo), emptyMap(), Version.of("0.8.0085")).single().release.version.toString())
        val update = Store.offers(listOf(repo), mapOf("com.example.counter" to Version.of("1.0.0")), Version.of("1.0")).single()
        assertTrue(update.update)
        val current = Store.offers(listOf(repo), mapOf("com.example.counter" to Version.of("1.5")), Version.of("1.0")).single()
        assertTrue(current.current)
        assertFalse(current.update)
    }

    @Test fun theNewestReleaseWinsAcrossRepositories() {
        fun repo(url: String, version: String) = Repository.parse(url, """
            {"format":1,"addons":[{"id":"com.example.a","name":"A","releases":[{"version":"$version","url":"a.dlc","sha256":"${"f".repeat(64)}"}]}]}
        """.trimIndent())
        val first = repo("https://one.example/index.json", "1.0")
        val second = repo("https://two.example/index.json", "1.1")
        val tie = repo("https://three.example/index.json", "1.0")
        assertEquals("https://two.example/index.json", Store.offers(listOf(first, second), emptyMap(), null).single().repository.url)
        assertEquals("https://one.example/index.json", Store.offers(listOf(first, tie), emptyMap(), null).single().repository.url)
    }

    @Test fun downloadsAreCheckedAgainstTheIndex() {
        val bytes = "a package".toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val seen = mutableListOf<String>()
        val fetcher = Fetcher { url, _ -> seen += url; ByteArrayInputStream(bytes) }
        fun release(sha256: String, size: Long?) = Repository.parse("https://addons.example/index.json", """
            {"format":1,"addons":[{"id":"com.example.a","name":"A","releases":[{"version":"1.0","url":"a.dlc","sha256":"$sha256"${size?.let { ",\"size\":$it" } ?: ""}}]}]}
        """.trimIndent()).addons.single().releases.single()

        val target = tmp.root.resolve("a.dlc")
        var progress = 0L
        Store.download(release(sha, bytes.size.toLong()), fetcher, target) { progress = it }
        assertEquals("a package", target.readText())
        assertEquals(bytes.size.toLong(), progress)
        assertEquals(listOf("https://addons.example/a.dlc"), seen)

        val wrong = assertThrows(StoreException::class.java) { Store.download(release("0".repeat(64), null), fetcher, target) }
        assertEquals("the package does not match the digest in the index", wrong.message)
        assertFalse(target.exists())
        assertThrows(StoreException::class.java) { Store.download(release(sha, 3), fetcher, target) }
        assertFalse(target.exists())
        assertThrows(StoreException::class.java) { Store.download(release(sha, 100), fetcher, target) }
        assertFalse(target.exists())
        val broken = Fetcher { _, _ -> throw IOException("offline") }
        assertThrows(IOException::class.java) { Store.download(release(sha, null), broken, target) }
        assertFalse(target.exists())
    }

    @Test fun indexesAreReadWithALimit() {
        val big = Fetcher { _, _ -> ByteArrayInputStream(ByteArray((Repository.MAX_INDEX_BYTES + 1).toInt()) { ' '.code.toByte() }) }
        assertEquals("the index is larger than 2 MiB", assertThrows(StoreException::class.java) { Store.fetch("https://a.example/i.json", big) }.message)
        val ok = Fetcher { _, _ -> ByteArrayInputStream(index.toByteArray()) }
        assertEquals("com.example.counter", Store.fetch("https://a.example/i.json", ok).addons.single().id)
    }
}
