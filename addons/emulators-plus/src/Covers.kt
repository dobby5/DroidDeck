// Cover art for the ROMs, saved in the add-on's files: libretro's thumbnails by name, the eShop art of Switch titles,
// Nintendo's catalogue, PS2 covers by disc serial, GameTDB by GameCube and Wii disc ID, and the icon a PS3 game or a
// NUP carries itself.
import com.droiddeck.addon.app
import com.droiddeck.addon.await
import com.droiddeck.addon.obj
import kotlin.js.Date
import kotlin.js.JSON

object Covers {
    private const val MISS_RETRY_MS = 3.0 * 24 * 3600 * 1000
    private const val INDEX_TTL_MS = 14.0 * 24 * 3600 * 1000
    private const val MAX_PER_PASS = 40
    private const val MAX_ICON = 8 * 1024 * 1024
    private const val NINTENDO_SEARCH = "https://searching.nintendo-europe.com/en/select"
    private const val THUMBNAILS = "https://raw.githubusercontent.com/libretro-thumbnails"
    private const val PS2_COVERS = "https://raw.githubusercontent.com/xlenore/ps2-covers/main/covers/default"
    private val UNSAFE = Regex("[^A-Za-z0-9._() -]")

    fun key(rom: Rom): String = (if (rom.path.isNotEmpty()) fileName(rom.path) else "port-${rom.titleId}").replace(UNSAFE, "_").take(150)

    fun file(rom: Rom): String = "covers/${rom.platform}/${key(rom)}.img"

    /** The cover saved for [rom], as an image source. */
    fun cached(rom: Rom): String? = file(rom).takeIf { app.files.exists(it) && app.files.size(it) > 0 }?.let { "file:$it" }

    private fun missKey(rom: Rom) = "miss.${rom.platform}.${key(rom)}"

    private fun iconFile(id: String) = "icons/$id.img"

    /** The saved catalog icon of the Android emulator [id], or null. */
    fun icon(id: String): String? = iconFile(id).takeIf { app.files.exists(it) && app.files.size(it) > 0 }?.let { "file:$it" }

    /** Saves the catalog icons of [apps] that are not saved yet; true when one was saved. */
    suspend fun fetchIcons(apps: List<AndroidApp>, now: Double = Date.now()): Boolean {
        var found = false
        for (a in apps) {
            val url = a.icon?.takeIf { it.startsWith("https://") } ?: continue
            val missed = app.storage.get<Double>("iconMiss.${a.id}") ?: 0.0
            if (icon(a.id) != null || now - missed < MISS_RETRY_MS) continue
            if (try { save(url, iconFile(a.id)) } catch (e: Throwable) { false }) found = true else app.storage.set("iconMiss.${a.id}", now)
        }
        return found
    }

    private fun byTitleId(rom: Rom) = rom.titleId != null && rom.artUrl == null

    private fun indexMark(): String = "titledb " + Switch.header.orEmpty()

    private fun wanted(rom: Rom, now: Double): Boolean {
        if (cached(rom) != null) return false
        val platform = Platforms.byId(rom.platform)
        if (platform?.thumbnails.isNullOrEmpty() && rom.platform !in setOf("ps2", "ps3", "gc", "wii") && rom.titleId == null && rom.artUrl == null) return false
        val miss = app.storage.get<dynamic>(missKey(rom)) ?: return true
        if (byTitleId(rom)) {
            val noted = (miss.note as? String).orEmpty()
            if (!noted.startsWith("http") && noted != indexMark()) return true
        }
        return now - (miss.at as? Double ?: 0.0) >= MISS_RETRY_MS
    }

    /** Looks for covers of up to 40 ROMs that have none; true when one was found. */
    suspend fun fetchMissing(roms: List<Rom>): Boolean {
        var found = false
        var tries = 0
        val now = Date.now()
        for (rom in roms.distinctBy { it.id }) {
            if (!wanted(rom, now)) continue
            if (++tries > MAX_PER_PASS) break
            val target = file(rom)
            val own = try { ownIcon(rom, target) } catch (e: Throwable) { false }
            if (own) {
                app.storage.remove(missKey(rom))
                found = true
                continue
            }
            val url = try { findUrl(rom) } catch (e: Throwable) { app.log.warn("${rom.name}: ${message(e)}"); null }
            if (url != null && save(url, target)) {
                app.storage.remove(missKey(rom))
                found = true
            } else {
                app.storage.set(missKey(rom), obj("at" to now, "note" to (url ?: if (byTitleId(rom)) indexMark() else "")))
            }
        }
        return found
    }

    /** The icon a PS3 game folder or disc, or a NUP, carries, copied to [target]. */
    private suspend fun ownIcon(rom: Rom, target: String): Boolean {
        if (rom.path.isEmpty()) return false
        if (rom.platform == "ps3" && rom.directory) {
            val icon = joinPath(rom.path, "PS3_GAME/ICON0.PNG")
            val size = app.folders.stat(icon)?.size ?: return false
            if (size <= 0 || size > MAX_ICON) return false
            return app.folders.extract(icon, 0.0, size.toInt(), target).await() > 0
        }
        if (rom.platform == "ps3" && extension(rom.path) == "iso") {
            val (at, size) = isoFile(rom.path, "PS3_GAME/ICON0.PNG", MAX_ICON) ?: return false
            return app.folders.extract(rom.path, at, size, target).await() > 0
        }
        if (extension(rom.path) == "nup") {
            val p = Nup.packages(rom.path, rom.size).let { list -> list.firstOrNull { it.kind == TitleKind.BASE && it.iconSize > 0 } ?: list.firstOrNull { it.iconSize > 0 } }
                ?: return false
            val magic = app.folders.bytes(rom.path, p.iconAt, 4).await()
            if (!isImage(magic)) return false
            return app.folders.extract(rom.path, p.iconAt, p.iconSize, target).await() > 0
        }
        return false
    }

    fun isImage(b: String): Boolean = b.length >= 4 && (
        (byteAt(b, 0) == 0xFF && byteAt(b, 1) == 0xD8) || (byteAt(b, 0) == 0x89 && b.substring(1, 4) == "PNG"))

    private suspend fun save(url: String, target: String): Boolean {
        val r = app.net.request(url, timeout = 20000, save = target).await()
        val type = (r.headers["content-type"] as? String).orEmpty()
        val svg = url.endsWith(".svg") && type.startsWith("text/plain")
        if (r.ok && (r.saved ?: 0.0) > 0 && (type.isEmpty() || svg || type.startsWith("image/") || type.startsWith("application/octet-stream"))) return true
        app.files.delete(target)
        return false
    }

    private suspend fun exists(url: String): Boolean = try { app.net.request(url, method = "HEAD", timeout = 10000).await().status == 200 } catch (e: Throwable) { false }

    private suspend fun findUrl(rom: Rom): String? {
        if (rom.titleId != null || rom.artUrl != null) return rom.artUrl ?: Switch.title(rom.titleId)?.iconUrl ?: nintendoArt(rom.platform, rom.name)
        val name = withoutExtension(rom.path).removeSuffix(".dec")
        for (collection in Platforms.byId(rom.platform)?.thumbnails.orEmpty()) {
            val exact = thumbnailUrl(collection, name)
            if (exists(exact)) return exact
            nearest(name, names(collection))?.let { return thumbnailUrl(collection, it) }
        }
        return when (rom.platform) {
            "ps2" -> ps2Serial(rom.path)?.let { "$PS2_COVERS/$it.jpg" }
            "gc", "wii" -> discId(rom.path)?.let { id ->
                val region = when (id.getOrNull(3)) { 'P' -> "EN"; 'J' -> "JA"; 'K' -> "KO"; else -> "US" }
                "https://art.gametdb.com/wii/cover/$region/$id.png"
            }
            else -> null
        }?.takeIf { exists(it) }
    }

    // Spaces and punctuation; letters of every script stay, as Rhino's regular expressions have no Unicode classes.
    private val NOT_WORD = Regex("[\\s!-/:-@\\[-`{-~\u00a1-\u00bf\u00d7\u00f7\u2010-\u205e\u2122\u3000-\u303f\uff01-\uff0f]+")
    private val HEX_ID = Regex("^[0-9a-fA-F]{16}$")

    fun nintendoQuery(platform: String?, name: String): String? {
        val words = name.replace(NOT_WORD, " ").trim()
        if (words.isEmpty() || HEX_ID.matches(words)) return null
        val system = if (platform == "switch2") "nintendoswitch2" else "nintendoswitch_*"
        fun enc(v: String) = js("encodeURIComponent")(v).unsafeCast<String>()
        return "$NINTENDO_SEARCH?q=${enc(words)}&fq=${enc("type:GAME AND system_type:$system")}&rows=10&wt=json&fl=title,image_url_sq_s"
    }

    /** The square image of the release in Nintendo's search answer whose title is [name]. */
    fun nintendoMatch(answer: dynamic, name: String): String? {
        val docs = answer?.response?.docs.unsafeCast<Array<dynamic>?>() ?: return null
        val want = Switch.nameKey(name).ifEmpty { return null }
        return docs.firstOrNull { Switch.nameKey((it.title as? String).orEmpty()) == want }
            ?.image_url_sq_s?.unsafeCast<String?>()?.takeIf { it.startsWith("https://") }
    }

    /** Nintendo's own catalogue, for Switch and Switch 2 games titledb has no art for. */
    private suspend fun nintendoArt(platform: String?, name: String): String? {
        val url = nintendoQuery(platform, name) ?: return null
        val r = app.net.request(url, timeout = 15000).await()
        if (!r.ok || r.body.isEmpty()) return null
        return nintendoMatch(JSON.parse(r.body), name)
    }

    private val UNSAFE_THUMB = Regex("[&*/:`<>?\\\\|\"]")

    fun thumbnailUrl(collection: String, title: String): String =
        "$THUMBNAILS/$collection/master/Named_Boxarts/" + js("encodeURIComponent")(title.replace(UNSAFE_THUMB, "_") + ".png").unsafeCast<String>()

    private val TAGS = Regex("[(\\[]([^)\\]]*)[)\\]]")
    private val TAG_TEXT = Regex("\\s*[(\\[][^)\\]]*[)\\]]")
    private val NOT_ALNUM = Regex("[^a-z0-9]+")

    private fun tags(name: String): List<String> = TAGS.findAll(name).map { it.groupValues[1].lowercase() }.toList()

    fun base(name: String): String = name.replace(TAG_TEXT, " ").lowercase().replace(NOT_ALNUM, " ")
        .split(' ').filter { it.isNotEmpty() && it != "the" && it != "a" }.joinToString(" ")

    /** Of the collection's [candidates], the one named like [name], in its region if there is one. */
    fun nearest(name: String, candidates: List<String>): String? {
        if (candidates.isEmpty()) return null
        val want = base(name).ifEmpty { return null }
        val same = candidates.filter { base(it) == want }
        if (same.isEmpty()) return null
        val region = tags(name).firstOrNull { it in setOf("usa", "europe", "japan", "world", "korea") } ?: "usa"
        return same.firstOrNull { region in tags(it) } ?: same.firstOrNull { "usa" in tags(it) } ?: same.first()
    }

    private val names = HashMap<String, List<String>>()

    /** The box art names of a libretro thumbnail collection, kept for two weeks. */
    private suspend fun names(collection: String): List<String> {
        names[collection]?.let { return it }
        val cache = "covers/index-$collection.txt"
        val stamp = app.storage.get<Double>("index.$collection") ?: 0.0
        if (app.files.exists(cache) && Date.now() - stamp < INDEX_TTL_MS) return app.files.read(cache).lines().filter { it.isNotEmpty() }.also { names[collection] = it }
        val list = try {
            val top = app.net.request("https://api.github.com/repos/libretro-thumbnails/$collection/contents/",
                json = JSON.parse<Any>("""[{"name":true,"sha":true}]""")).await()
            val sha = top.json.unsafeCast<Array<dynamic>?>()?.firstOrNull { it.name == "Named_Boxarts" }?.sha as? String
            if (sha == null) null else {
                val tree = app.net.request("https://api.github.com/repos/libretro-thumbnails/$collection/git/trees/$sha",
                    json = JSON.parse<Any>("""{"tree":[{"path":true}]}"""), timeout = 30000).await()
                tree.json?.tree.unsafeCast<Array<dynamic>?>()?.mapNotNull { (it.path as? String)?.takeIf { p -> p.endsWith(".png") }?.removeSuffix(".png") }
            }
        } catch (e: Throwable) {
            app.log.warn("index $collection: ${message(e)}")
            null
        }
        if (list == null) return (if (app.files.exists(cache)) app.files.read(cache).lines().filter { it.isNotEmpty() } else emptyList()).also { names[collection] = it }
        app.files.write(cache, list.joinToString("\n"))
        app.storage.set("index.$collection", Date.now())
        names[collection] = list
        return list
    }

    /** The place and size of [path] inside an ISO 9660 image, or null. */
    suspend fun isoFile(image: String, path: String, maxSize: Int): Pair<Double, Int>? {
        if (extension(image) != "iso") return null
        suspend fun read(lba: Double, length: Int): String = app.folders.bytes(image, lba * 2048, length).await()
        val pvd = read(16.0, 2048)
        if (pvd.length < 2048 || ascii(pvd, 1, 5) != "CD001") return null
        var lba = le32(pvd, 156 + 2)
        var size = le32(pvd, 156 + 10)
        val parts = path.split('/')
        for ((i, part) in parts.withIndex()) {
            val dir = read(lba, size.toInt().coerceAtMost(256 * 1024))
            var at = 0
            var hit = false
            while (at < dir.length) {
                val len = byteAt(dir, at)
                if (len == 0) { at = (at / 2048 + 1) * 2048; continue }
                val name = ascii(dir, at + 33, byteAt(dir, at + 32)).substringBefore(';')
                if (name.equals(part, ignoreCase = true)) {
                    lba = le32(dir, at + 2); size = le32(dir, at + 10); hit = true; break
                }
                at += len
            }
            if (!hit) return null
            if (i == parts.lastIndex) return if (size > 0 && size <= maxSize) (lba * 2048) to size.toInt() else null
        }
        return null
    }

    private val BOOT2 = Regex("BOOT2\\s*=\\s*cdrom0:\\\\?([A-Z]{4})_(\\d{3})\\.(\\d{2})")

    fun serialFromCnf(cnf: String): String? = BOOT2.find(cnf)?.let { "${it.groupValues[1]}-${it.groupValues[2]}${it.groupValues[3]}" }

    private suspend fun ps2Serial(path: String): String? {
        val (at, size) = isoFile(path, "SYSTEM.CNF", 4096) ?: return null
        return serialFromCnf(app.folders.bytes(path, at, size).await())
    }

    private val ALNUM = Regex("^[A-Za-z0-9]{6}$")

    private suspend fun discId(path: String): String? {
        val offset = when (extension(path)) { "iso", "gcm" -> 0.0; "wbfs" -> 512.0; else -> return null }
        return app.folders.bytes(path, offset, 6).await().takeIf { ALNUM.matches(it) }
    }
}
