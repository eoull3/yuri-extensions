package eu.kanade.tachiyomi.extension.ar.yurimoonsub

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
import org.jsoup.Jsoup
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.OffsetDateTime

class YuriMoonSub : HttpSource() {

    override val name = "YuriMoonSub"
    override val baseUrl = "https://yurimoonsub.blogspot.com"
    override val lang = "ar"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add("Referer", "$baseUrl/")

    // ---------- Lists ----------

    override suspend fun getPopularManga(page: Int): MangasPage =
        MangasPage(fetchWorksByLabel("Update"), false)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        MangasPage(fetchWorksByLabel("Update"), false)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val genre = (filters.filterIsInstance<GenreFilter>().firstOrNull()?.state ?: 0)
            .let { if (it == 0) null else GENRES.getOrNull(it - 1) }
        val status = (filters.filterIsInstance<StatusFilter>().firstOrNull()?.state ?: 0)
            .let { if (it == 0) null else STATUSES.getOrNull(it - 1) }

        var works = when {
            query.isNotBlank() -> fetchFeedEntries(
                "$baseUrl/feeds/posts/default?q=${encode(query)}&alt=json&max-results=50",
            ).filter { "Update" in it.labels }.map { it.toSManga() }
            genre != null -> fetchWorksByLabel(genre)
            status != null -> fetchWorksByLabel(status)
            else -> fetchWorksByLabel("Update")
        }
        if (genre != null && query.isNotBlank()) {
            works = works.filter { genre in (it.genre ?: "") }
        }
        if (status != null && (query.isNotBlank() || genre != null)) {
            val wanted = if (status == "مكتمل") SManga.COMPLETED else SManga.ONGOING
            works = works.filter { it.status == wanted }
        }
        return MangasPage(works, false)
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("التصنيف والحالة يعملان من وسوم الموقع"),
        GenreFilter(),
        StatusFilter(),
    )

    private class GenreFilter : Filter.Select<String>("التصنيف", arrayOf("الكل") + GENRES)
    private class StatusFilter : Filter.Select<String>("الحالة", arrayOf("الكل") + STATUSES)

    private suspend fun fetchWorksByLabel(label: String): List<SManga> =
        fetchAllFeedEntries(label)
            .filter { "Update" in it.labels }
            .map { it.toSManga() }

    // ---------- Details & chapters ----------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val meta = parseMeta(manga.url)
        var updated = manga
        var workLabel = meta.label

        if (fetchDetails || workLabel == null) {
            val html = getString(baseUrl + mangaPath(manga.url))
            val doc = Jsoup.parse(html, baseUrl)
            if (workLabel == null) {
                workLabel = CLWD_REGEX.find(html)?.groupValues?.get(1)
            }
            if (fetchDetails) {
                updated = SManga.create().apply {
                    url = manga.url
                    title = manga.title
                    thumbnail_url = doc.selectFirst("img[src*=blogger.googleusercontent.com]")
                        ?.absUrl("src")?.takeIf { it.isNotBlank() } ?: manga.thumbnail_url
                    description = doc.selectFirst("#synopsis")?.text()?.trim()
                        ?.removePrefix("القصة")?.trim()
                    genre = meta.genres.takeIf { it.isNotEmpty() }?.joinToString(", ")
                    status = meta.status
                    author = "YuriMoonSub"
                    initialized = true
                }
            }
        }

        val chapterList = if (fetchChapters) {
            val label = workLabel ?: throw Exception("تعذّر تحديد وسم العمل في الموقع")
            fetchAllFeedEntries(label)
                .filter { "Chapter" in it.labels }
                .map { entry ->
                    SChapter.create().apply {
                        url = entry.path
                        name = entry.title
                        chapter_number = CHAPTER_NUMBER_REGEX.find(entry.title)
                            ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                        date_upload = entry.publishedMillis
                        scanlator = "YuriMoonSub"
                    }
                }
        } else {
            chapters
        }

        return SMangaUpdate(updated, chapterList)
    }

    override fun getMangaUrl(manga: SManga): String = baseUrl + mangaPath(manga.url)

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    // ---------- Pages ----------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val html = getString(getChapterUrl(chapter))
        val doc = Jsoup.parse(html, baseUrl)
        val images = doc.select("img[src*=blogger.googleusercontent.com]")
            .map { it.absUrl("src") }
            .filter { it.isNotBlank() }
            .distinct()
        if (images.isEmpty()) throw Exception("لا توجد صفحات في هذا الفصل")
        return images.mapIndexed { index, imageUrl -> Page(index, "", imageUrl) }
    }

    // ---------- Blogger feed ----------

    private data class FeedEntry(
        val title: String,
        val path: String,
        val labels: List<String>,
        val thumbnail: String?,
        val publishedMillis: Long,
    ) {
        fun toSManga(): SManga {
            val workLabel = labels.firstOrNull { it !in KNOWN_LABELS && it !in GENRE_LABELS }
            val genres = labels.filter { it in GENRE_LABELS }
            val status = when {
                "مكتمل" in labels -> SManga.COMPLETED
                "مستمر" in labels -> SManga.ONGOING
                else -> SManga.UNKNOWN
            }
            val meta = listOf(
                encode(workLabel ?: ""),
                encode(genres.joinToString(",")),
                status.toString(),
            ).joinToString("|")
            return SManga.create().apply {
                url = "$path#$meta"
                title = this@FeedEntry.title
                thumbnail_url = thumbnail
                genre = genres.joinToString(", ").ifBlank { null }
                this.status = status
                author = "YuriMoonSub"
            }
        }
    }

    private suspend fun fetchAllFeedEntries(label: String): List<FeedEntry> {
        val collected = LinkedHashMap<String, FeedEntry>()
        var start = 1
        while (true) {
            val entries = fetchFeedEntries(
                "$baseUrl/feeds/posts/default/-/${encode(label)}" +
                    "?alt=json&max-results=50&start-index=$start",
            )
            if (entries.isEmpty()) break
            entries.forEach { collected[it.path] = it }
            if (entries.size < 50) break
            start += 50
            if (start > 1000) break
        }
        return collected.values.toList()
    }

    private suspend fun fetchFeedEntries(url: String): List<FeedEntry> {
        val root = Json.parseToJsonElement(getString(url)).jsonObject
        val feed = root["feed"]?.jsonObject ?: return emptyList()
        val entries = feed["entry"] as? JsonArray ?: return emptyList()
        return entries.mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            val title = entry.textOf("title") ?: return@mapNotNull null
            val alternate = (entry["link"] as? JsonArray)
                ?.mapNotNull { it as? JsonObject }
                ?.firstOrNull { it["rel"]?.jsonPrimitive?.contentOrNull == "alternate" }
                ?.get("href")?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val labels = (entry["category"] as? JsonArray)
                ?.mapNotNull { (it as? JsonObject)?.get("term")?.jsonPrimitive?.contentOrNull }
                ?: emptyList()
            val thumbnail = entry["media\$thumbnail"]?.jsonObject
                ?.get("url")?.jsonPrimitive?.contentOrNull
                ?.replace("/s72-c/", "/s600/")
            val published = entry.textOf("published")?.let {
                runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull()
            } ?: 0L
            FeedEntry(
                title = title.trim(),
                path = alternate.removePrefix(baseUrl),
                labels = labels,
                thumbnail = thumbnail,
                publishedMillis = published,
            )
        }
    }

    private fun JsonObject.textOf(key: String): String? =
        this[key]?.jsonObject?.get("\$t")?.jsonPrimitive?.contentOrNull

    private suspend fun getString(url: String): String {
        val request = Request.Builder().url(url).headers(headers).build()
        return client.newCall(request).awaitSuccess().use { response ->
            response.body.string()
        }
    }

    // ---------- Helpers ----------

    private data class Meta(val label: String?, val genres: List<String>, val status: Int)

    private fun parseMeta(url: String): Meta {
        val fragment = url.substringAfter('#', "")
        if (fragment.isBlank()) return Meta(null, emptyList(), SManga.UNKNOWN)
        val parts = fragment.split('|')
        return Meta(
            label = parts.getOrNull(0)?.let { decode(it) }?.ifBlank { null },
            genres = parts.getOrNull(1)?.let { decode(it) }
                ?.split(',')?.filter { it.isNotBlank() } ?: emptyList(),
            status = parts.getOrNull(2)?.toIntOrNull() ?: SManga.UNKNOWN,
        )
    }

    private fun mangaPath(url: String): String {
        val noFragment = url.substringBefore('#')
        return if (noFragment.startsWith("http")) noFragment.removePrefix(baseUrl) else noFragment
    }

    companion object {
        private val CLWD_REGEX = Regex("""clwd\.run\('([^']+)'\)""")
        private val CHAPTER_NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)""")

        private val GENRES = arrayOf(
            "يوري", "شوجو آي", "رومانسي", "دراما", "كوميديا", "حياة مدرسية",
            "شريحة من الحياة", "تاريخي", "غموض", "فانتازيا", "مأساة", "ايتشي",
            "بالغ", "مانهوا", "مانجا", "مانها", "أكشن", "خيال علمي", "نفسي", "طبي", "موسيقي",
        )
        private val STATUSES = arrayOf("مستمر", "مكتمل")

        private val KNOWN_LABELS = setOf(
            "Project", "Series", "Update", "Chapter", "مشروع", "مستمر", "مكتمل",
        )
        private val GENRE_LABELS = GENRES.toSet() + setOf("اكشن", "جنون", "اوميغافريس")

        private fun encode(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        private fun decode(value: String): String =
            runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }
}
