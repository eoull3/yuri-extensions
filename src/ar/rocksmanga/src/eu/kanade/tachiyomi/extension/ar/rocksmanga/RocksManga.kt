package eu.kanade.tachiyomi.extension.ar.rocksmanga

import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.Request
import java.net.URLEncoder
import java.time.OffsetDateTime

/**
 * Rocks Manga (روكس مانجا), via the site's own public JSON API.
 *
 * The previously available source pointed chapter images at a dead host
 * ("لم يتم العثور على خادم باسم المضيف المحدد"). This source talks to the
 * current API host (api.rocksmanga.com) and rewrites the API's
 * "/storage/..." image paths onto the current image CDN
 * (cdn.rocksmanga.com), which serves covers and chapter pages.
 *
 * Verified live on 2026-12-25: catalogue of 409 works, 20 per API page,
 * no login or age gate needed for lists, details, chapters or pages.
 */
class RocksManga : HttpSource() {

    override val name = "Rocks Manga"
    override val baseUrl = "https://rocksmanga.com"
    override val lang = "ar"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add("Referer", "$baseUrl/")
        .add("Accept", "application/json")
        .add("Accept-Language", "ar,en;q=0.8")

    // ---------- Lists ----------

    override suspend fun getPopularManga(page: Int): MangasPage =
        listingPage(page, "most_viewed")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listingPage(page, "recently_updated")

    private suspend fun listingPage(page: Int, sort: String): MangasPage =
        parseListing(getJson("$API_URL/manga?sort=$sort&page=$page"), page)

    private fun parseListing(root: JsonObject, page: Int): MangasPage {
        val items = (root["items"] as? JsonArray).orEmpty()
        val mangas = items.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val slug = item.textOf("slug") ?: return@mapNotNull null
            SManga.create().apply {
                url = "/manga/$slug"
                title = item.textOf("title")?.trim().orEmpty()
                thumbnail_url = imageUrl(item.textOf("cover_url"))
                status = parseStatus(item.textOf("status"))
            }
        }
        val total = root.textOf("total")?.toIntOrNull() ?: 0
        val pageSize = root.textOf("pageSize")?.toIntOrNull() ?: PAGE_SIZE
        return MangasPage(mangas, page * pageSize < total)
    }

    // ---------- Search & filters ----------

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val params = mutableListOf("page=$page", "sort=recently_updated")
        if (query.isNotBlank()) params += "search=${encode(query.trim())}"
        filters.filterIsInstance<TypeFilter>().firstOrNull()?.selected()
            ?.let { params += "type=$it" }
        filters.filterIsInstance<StatusFilter>().firstOrNull()?.selected()
            ?.let { params += "status=$it" }
        return parseListing(getJson("$API_URL/manga?${params.joinToString("&")}"), page)
    }

    override fun getFilterList(): FilterList = FilterList(
        TypeFilter(),
        StatusFilter(),
    )

    private class TypeFilter :
        Filter.Select<String>("النوع", arrayOf("الكل", "مانجا", "مانهوا", "مانها", "كوميك", "ون شوت")) {
        fun selected(): String? = TYPES.getOrNull(state - 1)
    }

    private class StatusFilter :
        Filter.Select<String>("الحالة", arrayOf("الكل", "مستمرة", "مكتملة", "متوقفة")) {
        fun selected(): String? = STATUSES.getOrNull(state - 1)
    }

    // ---------- Details & chapters ----------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val slug = manga.url.removePrefix("/manga/").trim('/')
        var updated = manga
        if (fetchDetails) {
            val root = getJson("$API_URL/manga/$slug")
            val details = root["manga"] as? JsonObject ?: root
            updated = SManga.create().apply {
                url = manga.url
                title = details.textOf("title")?.trim()?.ifBlank { null } ?: manga.title
                thumbnail_url = imageUrl(details.textOf("cover_url")) ?: manga.thumbnail_url
                description = details.textOf("synopsis")?.trim()?.ifBlank { null }
                author = details.namesOf("authors")
                artist = details.namesOf("artists")
                genre = details.namesOf("genres")
                status = parseStatus(details.textOf("status"))
                initialized = true
            }
        }

        val chapterList = if (fetchChapters) {
            val root = getJson("$API_URL/manga/$slug/chapters")
            val items = (root["chapters"] as? JsonArray).orEmpty()
            items.mapNotNull { element ->
                val chapter = element as? JsonObject ?: return@mapNotNull null
                val number = chapter.textOf("number") ?: return@mapNotNull null
                val chapterTitle = chapter.textOf("title")?.trim()?.ifBlank { null }
                SChapter.create().apply {
                    url = "/manga/$slug/chapter/$number"
                    name = if (chapterTitle != null) {
                        "الفصل $number — $chapterTitle"
                    } else {
                        "الفصل $number"
                    }
                    chapter_number = number.toFloatOrNull() ?: -1f
                    date_upload = parseDate(chapter.textOf("created_at"))
                    scanlator = "Rocks Manga"
                }
            }.sortedByDescending { it.chapter_number }
        } else {
            chapters
        }

        return SMangaUpdate(updated, chapterList)
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    // ---------- Pages ----------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        // Chapter URL shape: /manga/<slug>/chapter/<number>
        val parts = chapter.url.trim('/').split('/')
        val slug = parts.getOrNull(1) ?: throw Exception("رابط فصل غير صالح")
        val number = parts.getOrNull(3) ?: throw Exception("رابط فصل غير صالح")
        val root = getJson("$API_URL/manga/$slug/chapter/${encode(number)}")
        val pages = ((root["chapter"] as? JsonObject)?.get("pages") as? JsonArray).orEmpty()
        val images = pages.mapNotNull { element ->
            imageUrl((element as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull)
        }.distinct()
        if (images.isEmpty()) throw Exception("لا توجد صفحات في هذا الفصل")
        return images.mapIndexed { index, imageUrl -> Page(index, "", imageUrl) }
    }

    // ---------- Helpers ----------

    private suspend fun getJson(url: String): JsonObject {
        val request = Request.Builder().url(url).headers(headers).build()
        val body = client.newCall(request).awaitSuccess().use { it.body.string() }
        return Json.parseToJsonElement(body).jsonObject
    }

    /**
     * API image paths look like "/storage/chapters/10116/pages/1.webp?ver=...";
     * the same file is served by the image CDN without the "/storage" prefix.
     */
    private fun imageUrl(path: String?): String? {
        if (path.isNullOrBlank()) return null
        return when {
            path.startsWith("http") -> path
            path.startsWith("/storage/") -> CDN_URL + path.removePrefix("/storage")
            path.startsWith("/") -> CDN_URL + path
            else -> "$CDN_URL/$path"
        }
    }

    private fun JsonObject.textOf(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.namesOf(key: String): String? =
        (this[key] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.textOf("name")?.trim()?.ifBlank { null } }
            ?.distinct()
            ?.joinToString(", ")
            ?.ifBlank { null }

    private fun JsonArray?.orEmpty(): JsonArray = this ?: JsonArray(emptyList())

    private fun parseStatus(value: String?): Int = when (value) {
        "RELEASING" -> SManga.ONGOING
        "COMPLETED" -> SManga.COMPLETED
        "ON_HOLD" -> SManga.ON_HIATUS
        "CANCELLED" -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        return runCatching {
            OffsetDateTime.parse(value).toInstant().toEpochMilli()
        }.getOrDefault(0L)
    }

    companion object {
        private const val API_URL = "https://api.rocksmanga.com"
        private const val CDN_URL = "https://cdn.rocksmanga.com"
        private const val PAGE_SIZE = 20

        private val TYPES = listOf("MANGA", "MANHWA", "MANHUA", "COMIC", "ONE_SHOT")
        private val STATUSES = listOf("RELEASING", "COMPLETED", "ON_HOLD")

        private fun encode(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}
