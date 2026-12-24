package eu.kanade.tachiyomi.extension.ar.nijitranslations

import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.delay
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Niji Translations (Madara / WordPress).
 *
 * The site mixes manga with anime (video) works. Anime is excluded:
 * - Listing/genre pages mark each work with a type class
 *   (`page-item-detail manga` vs `page-item-detail video`); only manga is kept.
 * - Search results carry the work's genres; works tagged «أنمي» are dropped.
 * - Details/chapters are only reachable for works that passed those filters.
 */
class NijiTranslations : HttpSource() {

    override val name = "Niji Translations"
    override val baseUrl = "https://niji-translations.com"
    override val lang = "ar"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add("Referer", "$baseUrl/")
        // The site's Mod_Security answers 406 without an Accept header.
        .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .add("Accept-Language", "ar,en;q=0.8")

    // ---------- Lists ----------

    override suspend fun getPopularManga(page: Int): MangasPage =
        listingPage(page, "views")

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        listingPage(page, "latest")

    private suspend fun listingPage(page: Int, orderBy: String): MangasPage =
        aggregateListing(page) { sitePage ->
            "$baseUrl/manga/" + (if (sitePage > 1) "page/$sitePage/" else "") +
                "?m_orderby=$orderBy"
        }

    /**
     * The site shows only 12 works per page, and after dropping anime/video
     * entries a page can shrink to a handful. The whole archive is only
     * 10 site pages (112 works, ~86 manga), so fetch all of them per app
     * page: the full catalogue shows up at once without depending on
     * scroll-triggered pagination.
     */
    private suspend fun aggregateListing(
        page: Int,
        urlForSitePage: (Int) -> String,
    ): MangasPage {
        val mangas = mutableListOf<SManga>()
        val seen = mutableSetOf<String>()
        val firstSitePage = (page - 1) * SITE_PAGES_PER_APP_PAGE + 1
        var hasNext = false
        var firstError: Exception? = null
        for (i in 0 until SITE_PAGES_PER_APP_PAGE) {
            val sitePage = firstSitePage + i
            if (i > 0) delay(PAGE_DELAY_MS)
            val doc = try {
                getDocumentWithRetry(urlForSitePage(sitePage))
            } catch (e: Exception) {
                // A single site page failing (the site's Mod_Security
                // intermittently answers 406, and TLS errors happen on
                // device) must not silently truncate the whole listing to
                // the first page's handful of manga: skip that page and
                // keep aggregating the rest.
                if (firstError == null) firstError = e
                continue
            }
            if (doc.select("div.page-item-detail").isEmpty()) {
                // Past the last site page: nothing more to aggregate.
                hasNext = false
                break
            }
            val (items, next) = parseListing(doc, sitePage)
            items.filter { seen.add(it.url) }.forEach(mangas::add)
            hasNext = next
            // Do not stop early on pagination parsing: page 1's title has
            // no «من N» total, so keep fetching until the site pages run
            // out or the per-app-page budget is spent.
        }
        if (mangas.isEmpty() && firstError != null) throw firstError
        return MangasPage(mangas, hasNext)
    }

    private suspend fun getDocumentWithRetry(url: String): Document {
        var lastError: Exception? = null
        for (attempt in 0 until PAGE_ATTEMPTS) {
            try {
                return getDocument(url)
            } catch (e: Exception) {
                lastError = e
                if (attempt < PAGE_ATTEMPTS - 1) delay(RETRY_DELAY_MS * (attempt + 1))
            }
        }
        throw lastError ?: Exception("تعذّر تحميل الصفحة")
    }

    private fun parseListing(doc: Document, page: Int): Pair<List<SManga>, Boolean> {
        // Only manga-type works; `video` items are the anime entries.
        val mangas = doc.select("div.page-item-detail.manga").mapNotNull { item ->
            val link = item.selectFirst(".post-title a") ?: return@mapNotNull null
            SManga.create().apply {
                url = link.absUrl("href").removePrefix(baseUrl)
                title = link.text().trim()
                thumbnail_url = item.selectFirst("img")?.imageUrl()
            }
        }
        // Page titles look like «الصفحة 5 من 10»; trust that first, then
        // fall back to pagination links in their possible shapes.
        val totalPages = TOTAL_PAGES_REGEX.find(doc.title())
            ?.groupValues?.get(1)?.toIntOrNull()
        val hasNext = if (totalPages != null) {
            page < totalPages
        } else {
            doc.select(
                "a.next, a[href*=\"/page/${page + 1}/\"], " +
                    "a[href*=\"/page/${page + 1}?\"], a[href*=\"paged=${page + 1}\"]",
            ).isNotEmpty()
        }
        return mangas to hasNext
    }

    // ---------- Search & filters ----------

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val genre = (filters.filterIsInstance<GenreFilter>().firstOrNull()?.state ?: 0)
            .let { if (it == 0) null else GENRES.getOrNull(it - 1) }

        if (query.isBlank() && genre != null) {
            return aggregateListing(page) { sitePage ->
                "$baseUrl/manga-genre/${encode(genre)}/" +
                    (if (sitePage > 1) "page/$sitePage/" else "")
            }
        }

        val searchUrl = baseUrl + (if (page > 1) "/page/$page/" else "/") +
            "?s=${encode(query)}&post_type=wp-manga"
        val doc = getDocument(searchUrl)
        val mangas = doc.select("div.tab-summary").mapNotNull { item ->
            val genres = item.genresOf()
            // Drop anime works from search results.
            if (ANIME_GENRE in genres) return@mapNotNull null
            if (genre != null && genre !in genres) return@mapNotNull null
            val link = item.selectFirst(".post-title a") ?: return@mapNotNull null
            SManga.create().apply {
                url = link.absUrl("href").removePrefix(baseUrl)
                title = link.text().trim()
                thumbnail_url = item.selectFirst(".tab-thumb img, img")?.imageUrl()
                this.genre = genres.joinToString(", ").ifBlank { null }
                status = parseStatus(item.infoValue("الحاله") ?: item.infoValue("الحالة"))
            }
        }
        val hasNext = doc.select(
            "a.next, a[href*=\"/page/${page + 1}/\"], " +
                "a[href*=\"/page/${page + 1}?\"], a[href*=\"paged=${page + 1}\"]",
        ).isNotEmpty()
        return MangasPage(mangas, hasNext)
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("الأنمي مستبعد دائمًا — مانجا فقط"),
        GenreFilter(),
    )

    private class GenreFilter : Filter.Select<String>("التصنيف", arrayOf("الكل") + GENRES)

    // ---------- Details & chapters ----------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val doc = getDocument(baseUrl + manga.url)
        var updated = manga
        if (fetchDetails) {
            val genres = doc.select(".genres-content a").map { it.text().trim() }
                .filter { it.isNotBlank() }
            updated = SManga.create().apply {
                url = manga.url
                title = doc.selectFirst(".post-title h1")?.text()?.trim()
                    ?.ifBlank { null } ?: manga.title
                thumbnail_url = doc.selectFirst(".summary_image img")?.imageUrl()
                    ?: manga.thumbnail_url
                description = doc.selectFirst(".description-summary .summary__content, .summary__content")
                    ?.text()?.trim()?.ifBlank { null }
                author = doc.infoValue("المانجاكا")
                artist = doc.infoValue("الرسام")
                genre = genres.joinToString(", ").ifBlank { null }
                status = parseStatus(doc.infoValue("الحاله") ?: doc.infoValue("الحالة"))
                initialized = true
            }
        }

        val chapterList = if (fetchChapters) {
            val mangaId = doc.selectFirst("#manga-chapters-holder")?.attr("data-id")
                ?.ifBlank { null } ?: throw Exception("تعذّر تحديد معرّف العمل في الموقع")
            val body = FormBody.Builder()
                .add("action", "manga_get_chapters")
                .add("manga", mangaId)
                .build()
            val request = Request.Builder()
                .url("$baseUrl/wp-admin/admin-ajax.php")
                .headers(headers)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(body)
                .build()
            val html = client.newCall(request).awaitSuccess().use { it.body.string() }
            Jsoup.parse(html, baseUrl).select("li.wp-manga-chapter").mapNotNull { li ->
                val link = li.selectFirst("a") ?: return@mapNotNull null
                val chapterName = link.text().trim()
                // Safety net: never surface movie/video entries as chapters.
                if (chapterName.equals("movie", ignoreCase = true)) return@mapNotNull null
                SChapter.create().apply {
                    url = link.absUrl("href").removePrefix(baseUrl)
                    name = chapterName
                    chapter_number = CHAPTER_NUMBER_REGEX.find(chapterName)
                        ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
                    date_upload = parseDate(
                        li.selectFirst(".chapter-release-date i, .chapter-release-date")
                            ?.text()?.trim(),
                    )
                    scanlator = "Niji Translations"
                }
            }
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
        val doc = getDocument(getChapterUrl(chapter))
        val images = doc.select("img.wp-manga-chapter-img")
            .mapNotNull { it.imageUrl() }
            .distinct()
        if (images.isEmpty()) throw Exception("لا توجد صفحات في هذا الفصل")
        return images.mapIndexed { index, imageUrl -> Page(index, "", imageUrl) }
    }

    // ---------- Helpers ----------

    private suspend fun getDocument(url: String): Document {
        val request = Request.Builder().url(url).headers(headers).build()
        val html = client.newCall(request).awaitSuccess().use { it.body.string() }
        return Jsoup.parse(html, baseUrl)
    }

    private fun Element.imageUrl(): String? =
        listOf("data-src", "src")
            .map { absUrl(it) }
            .firstOrNull { it.isNotBlank() && "dflazy" !in it }

    /** Genres listed in a search-result summary block. */
    private fun Element.genresOf(): List<String> =
        select(".post-content_item.mg_genres .summary-content a, .genres-content a")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .ifEmpty {
                infoValue("التصنيفات")?.split(',')
                    ?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()
            }

    /** Value of a Madara info row (e.g. الحاله / المانجاكا) by its Arabic label. */
    private fun Element.infoValue(label: String): String? =
        select(".post-content_item").firstNotNullOfOrNull { item ->
            val heading = item.selectFirst(".summary-heading")?.text()?.trim()
            if (heading == label) {
                item.selectFirst(".summary-content")?.text()?.trim()?.ifBlank { null }
            } else {
                null
            }
        }

    private fun parseStatus(value: String?): Int = when {
        value == null -> SManga.UNKNOWN
        "مكتمل" in value -> SManga.COMPLETED
        "مستمر" in value -> SManga.ONGOING
        "متوقف" in value -> SManga.ON_HIATUS
        "ملغي" in value || "ملغى" in value -> SManga.CANCELLED
        else -> SManga.UNKNOWN
    }

    private fun parseDate(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        // Site dates look like: يوليو 18, 2025
        val normalized = ARABIC_MONTHS.entries.fold(value) { acc, (ar, en) ->
            acc.replace(ar, en)
        }
        return runCatching {
            SimpleDateFormat("MMMM d, yyyy", Locale.ENGLISH).parse(normalized)?.time ?: 0L
        }.getOrDefault(0L)
    }

    companion object {
        private const val SITE_PAGES_PER_APP_PAGE = 10
        private const val PAGE_ATTEMPTS = 3
        private const val PAGE_DELAY_MS = 350L
        private const val RETRY_DELAY_MS = 700L
        private val TOTAL_PAGES_REGEX = Regex("""من\s+(\d+)""")
        private const val ANIME_GENRE = "أنمي"
        private val CHAPTER_NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)""")

        // Site genres, minus «أنمي» which is always excluded.
        private val GENRES = arrayOf(
            "أكشن", "أيتشي", "تاريخي", "تحري", "حريم", "خيال علمي", "دانجوشي",
            "دراما", "رعب", "رومانسي", "رياضي", "شريحه حياتيه", "شوجو أي", "طبخ",
            "غموض", "فانتازيا", "كوميدي", "كوميك", "مانجا", "مانهو", "مدرسي",
            "مغامرات", "موسيقي", "نفسي", "واقعي", "ون شوت", "يوري", "يوري خفيف",
        )

        private val ARABIC_MONTHS = mapOf(
            "يناير" to "January", "فبراير" to "February", "مارس" to "March",
            "أبريل" to "April", "ابريل" to "April", "مايو" to "May",
            "يونيو" to "June", "يوليو" to "July", "أغسطس" to "August",
            "اغسطس" to "August", "سبتمبر" to "September", "أكتوبر" to "October",
            "اكتوبر" to "October", "نوفمبر" to "November", "ديسمبر" to "December",
        )

        private fun encode(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}
