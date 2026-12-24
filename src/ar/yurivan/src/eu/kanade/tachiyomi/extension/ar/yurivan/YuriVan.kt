package eu.kanade.tachiyomi.extension.ar.yurivan

import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * YuriVan (https://www.yurivan.com/ar) — images only.
 *
 * The site's Arabic translation is a captions overlay rendered in the web
 * reader; the page images themselves are in the original language (usually
 * English). Tachimanga's reader cannot render caption overlays, so this
 * source deliberately serves the page images as-is, at the user's request.
 *
 * The site sits behind Cloudflare plus an 18+ age gate. Both are solved
 * once inside the app's WebView (open the source website from the source
 * menu, pass the check and the age gate); the app then reuses the
 * cf_clearance / age-gate cookies for this source's requests.
 *
 * Structure (verified by live browser inspection, 2026-12-24):
 * - Explore: /ar/explore/yuri-manga?page=N — cards link to /ar/story/<uuid>,
 *   covers on img.yurivan.com/published/seed/<uuid>/…webp
 * - Story: H1 title, cover, "حالة السلسلة: …" status, Arabic synopsis,
 *   author, tag chips (/ar?tag=<slug>), full chapter list on one page,
 *   chapter links /ar/story/<uuid>/read?chapter=<N>
 * - Reader: page <img> elements, img.yurivan.com/published/seed/<seed>/0_<i>.jpg
 *   (seed UUID differs from the story UUID, so URLs are read from the page)
 * - Search: /ar?tag=manga&search=<query>, same card markup as explore
 */
class YuriVan : HttpSource() {

    override val name = "YuriVan"
    override val baseUrl = "https://www.yurivan.com"
    override val lang = "ar"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add("Referer", "$baseUrl/ar")
        .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .add("Accept-Language", "ar,en;q=0.8")

    // ---------- Lists ----------

    override suspend fun getPopularManga(page: Int): MangasPage =
        explorePage(page)

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        explorePage(page)

    private suspend fun explorePage(page: Int): MangasPage {
        val url = "$baseUrl/ar/explore/yuri-manga" + if (page > 1) "?page=$page" else ""
        return parseCards(getDocument(url), page)
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val tag = (filters.filterIsInstance<TagFilter>().firstOrNull()?.state ?: 0)
            .let { if (it == 0) null else TAGS.getOrNull(it - 1)?.second }
        return when {
            query.isNotBlank() -> {
                // Search results are a single page on the site.
                if (page > 1) return MangasPage(emptyList(), false)
                val tagParam = tag ?: "manga"
                parseCards(
                    getDocument("$baseUrl/ar?tag=$tagParam&search=${encode(query)}"),
                    page,
                    singlePage = true,
                )
            }
            tag != null -> {
                if (page > 1) return MangasPage(emptyList(), false)
                parseCards(getDocument("$baseUrl/ar?tag=$tag"), page, singlePage = true)
            }
            else -> explorePage(page)
        }
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("الصور بلغتها الأصلية (غالبًا إنجليزية)؛ العربية في الموقع طبقة نص لا تصل للقارئ"),
        TagFilter(),
    )

    private class TagFilter : Filter.Select<String>(
        "الوسم",
        arrayOf("الكل (مانجا يوري)") + TAGS.map { it.first }.toTypedArray(),
    )

    /**
     * Cards are anchors to /ar/story/<uuid> wrapping a cover image and the
     * title. Video/text works are dropped by their type badge when present;
     * the explore/search URLs above already scope to manga.
     */
    private fun parseCards(doc: Document, page: Int, singlePage: Boolean = false): MangasPage {
        val mangas = LinkedHashMap<String, SManga>()
        for (anchor in doc.select("a[href*=/story/]")) {
            val href = anchor.absUrl("href").substringBefore('?').substringBefore('#')
            val uuid = STORY_REGEX.find(href)?.groupValues?.get(1) ?: continue
            if (href.contains("/read")) continue
            val card = cardRoot(anchor)
            val cardTokens = card.text().split(Regex("\\s+")).toSet()
            if (NON_MANGA_BADGES.any { it in cardTokens }) continue

            val title = extractTitle(anchor, card) ?: continue
            val cover = card.select("img").firstNotNullOfOrNull { img ->
                imgUrl(img)?.takeIf { "img.yurivan.com" in it }
            } ?: continue

            mangas.getOrPut(uuid) {
                SManga.create().apply {
                    url = "/ar/story/$uuid"
                    this.title = title
                    thumbnail_url = cover
                }
            }
        }
        // Story links without any real card means we got a gate/sign-up page.
        val bodyText = doc.body().text()
        if (mangas.isEmpty() && (GATE_TITLES.any { it in bodyText } || doc.select("a[href*=/story/]").isNotEmpty())) {
            throw Exception(GATE_MESSAGE)
        }
        val hasNext = !singlePage && mangas.isNotEmpty() &&
            doc.select("a[href*=page=${page + 1}]").isNotEmpty()
        return MangasPage(mangas.values.toList(), hasNext)
    }

    /** Walk up a few levels to the element that also holds the cover/title. */
    private fun cardRoot(anchor: Element): Element {
        var current: Element = anchor
        repeat(4) {
            val parent = current.parent() ?: return current
            if (parent.select("a[href*=/story/]").size > 1) return current
            current = parent
            if (current.select("img").isNotEmpty()) return current
        }
        return current
    }

    private fun extractTitle(anchor: Element, card: Element): String? {
        val candidates = listOf(
            anchor.attr("title"),
            card.selectFirst("h2, h3, h4")?.text().orEmpty(),
            anchor.selectFirst("img")?.attr("alt").orEmpty(),
            card.selectFirst("img")?.attr("alt").orEmpty(),
        )
        for (candidate in candidates) {
            val cleaned = candidate.trim()
            if (cleaned.isNotBlank() && !cleaned.startsWith("Page ") && cleaned !in GATE_TITLES) return cleaned
        }
        // Fall back to the longest text node in the card that is not a
        // counter/badge line.
        return card.select("*").map { it.ownText().trim() }
            .filter { it.length >= 2 && !COUNTER_REGEX.matches(it) && it !in NON_MANGA_BADGES && it !in GATE_TITLES }
            .maxByOrNull { it.length }
    }

    // ---------- Details & chapters ----------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val doc = getDocument(getMangaUrl(manga))
        val updated = if (fetchDetails) parseDetails(doc, manga) else manga
        val chapterList = if (fetchChapters) parseChapters(doc, manga) else chapters
        return SMangaUpdate(updated, chapterList)
    }

    private fun parseDetails(doc: Document, manga: SManga): SManga {
        val bodyText = doc.body().text()
        val statusText = STATUS_REGEX.find(bodyText)?.groupValues?.get(1)?.trim().orEmpty()
        val author = doc.select("a[href*=author], a[href*=creator]")
            .firstOrNull()?.text()?.trim()?.ifBlank { null }
            ?: doc.select("*").firstOrNull { it.ownText().startsWith("بواسطة") }
                ?.ownText()?.removePrefix("بواسطة")?.trim()?.ifBlank { null }
        val genres = doc.select("a[href*=?tag=], a[href*=&tag=]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()
        // Synopsis: longest paragraph that is not boilerplate.
        val description = doc.select("p").map { it.text().trim() }
            .filter { it.length >= 40 }
            .maxByOrNull { it.length }
        val cover = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.startsWith("http") }
            ?: doc.select("img").firstNotNullOfOrNull { img ->
                imgUrl(img)?.takeIf { "img.yurivan.com" in it }
            }
        return SManga.create().apply {
            url = manga.url
            title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: manga.title
            thumbnail_url = cover ?: manga.thumbnail_url
            this.description = description
            this.author = author
            genre = genres.joinToString(", ").ifBlank { null }
            status = when {
                statusText.contains("مستمرة") || statusText.contains("مستمر") -> SManga.ONGOING
                statusText.contains("مكتملة") || statusText.contains("مكتمل") ||
                    statusText.contains("منتهية") -> SManga.COMPLETED
                statusText.contains("متوقفة") || statusText.contains("متوقف") -> SManga.ON_HIATUS
                statusText.contains("ملغاة") || statusText.contains("ملغي") -> SManga.CANCELLED
                else -> SManga.UNKNOWN
            }
            initialized = true
        }
    }

    private fun parseChapters(doc: Document, manga: SManga): List<SChapter> {
        val byNumber = LinkedHashMap<Float, SChapter>()
        for (anchor in doc.select("a[href*=read?chapter=], a[href*=read&chapter=]")) {
            val href = anchor.absUrl("href")
            val number = CHAPTER_PARAM_REGEX.find(href)?.groupValues?.get(1)?.toFloatOrNull()
                ?: continue
            var row: Element = anchor
            repeat(4) {
                val parent = row.parent() ?: return@repeat
                if (parent.select("a[href*=read?chapter=]").size > 1) return@repeat
                row = parent
                if (DATE_REGEX.containsMatchIn(row.text())) return@repeat
            }
            val rowText = row.text()
            val date = DATE_REGEX.find(rowText)?.value?.let { parseDate(it) } ?: 0L
            byNumber.getOrPut(number) {
                SChapter.create().apply {
                    url = "/ar/story/${storyUuid(manga.url)}/read?chapter=${formatChapter(number)}"
                    name = "الفصل ${formatChapter(number)}"
                    chapter_number = number
                    date_upload = date
                    scanlator = "YuriVan"
                }
            }
        }
        // Site lists newest first; keep that order for the app.
        return byNumber.values.sortedByDescending { it.chapter_number }
    }

    override fun getMangaUrl(manga: SManga): String =
        if (manga.url.startsWith("http")) manga.url else baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String =
        if (chapter.url.startsWith("http")) chapter.url else baseUrl + chapter.url

    // ---------- Pages ----------

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val html = getString(getChapterUrl(chapter))
        // Page images live in the DOM (lazy-loaded) and in the embedded
        // page data; collect every reader image URL from the raw HTML so
        // lazy placeholders (data: GIFs) do not hide real pages.
        val urls = PAGE_IMAGE_REGEX.findAll(html)
            .map { it.value.replace("\\/", "/") }
            .distinct()
            .sortedBy { PAGE_INDEX_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE }
            .toList()
        if (urls.isEmpty()) {
            throw Exception(
                "لا توجد صفحات. إن ظهر تحقق Cloudflare أو بوابة العمر، " +
                    "افتح موقع المصدر من داخل التطبيق وحلّهما مرة واحدة ثم أعد المحاولة",
            )
        }
        return urls.mapIndexed { index, imageUrl -> Page(index, "", imageUrl) }
    }

    // ---------- HTTP ----------

    private suspend fun getDocument(url: String): Document =
        Jsoup.parse(getString(url), baseUrl)

    private suspend fun getString(url: String): String {
        val request = Request.Builder().url(url).headers(headers).build()
        val body = client.newCall(request).awaitSuccess().use { response ->
            response.body.string()
        }
        if ("/age-gate" in body && "story/" !in body) {
            throw Exception(GATE_MESSAGE)
        }
        return body
    }

    private fun imgUrl(img: Element): String? {
        for (attr in listOf("src", "data-src", "data-lazy-src")) {
            val value = img.absUrl(attr)
            if (value.isNotBlank() && !value.startsWith("data:")) return value
        }
        val srcset = img.attr("srcset").ifBlank { img.attr("data-srcset") }
        return srcset.split(',').firstOrNull()?.trim()?.substringBefore(' ')
            ?.takeIf { it.startsWith("http") }
    }

    private fun storyUuid(url: String): String =
        STORY_REGEX.find(url)?.groupValues?.get(1) ?: url.trim('/').substringAfterLast('/')

    private fun formatChapter(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private fun parseDate(value: String): Long = runCatching {
        SimpleDateFormat("dd/MM/yyyy", Locale.US).parse(value)?.time ?: 0L
    }.getOrDefault(0L)

    companion object {
        private val STORY_REGEX = Regex("""/story/([0-9a-fA-F-]{36})""")
        private val CHAPTER_PARAM_REGEX = Regex("""[?&]chapter=(\d+(?:\.\d+)?)""")
        private val STATUS_REGEX = Regex("""حالة السلسلة\s*:\s*([^\s]+(?:\s[^\s]+)?)""")
        private val DATE_REGEX = Regex("""\d{2}/\d{2}/\d{4}""")
        private val COUNTER_REGEX = Regex("""^[\d.,]+\s*(فصلاً|فصل|مشاهدة|صفحة|K|M)?$""")
        private val PAGE_IMAGE_REGEX = Regex(
            """https:(?:\\?/){2}img\.yurivan\.com[^\s"'<>]+?0_\d+\.(?:jpg|jpeg|png|webp)""",
        )
        private val PAGE_INDEX_REGEX = Regex("""/0_(\d+)\.""")

        private val GATE_TITLES = setOf("إنشاء حساب مجاني")
        private const val GATE_MESSAGE =
            "ظهرت صفحة تحقق أو تسجيل بدل المحتوى. افتح موقع المصدر من داخل التطبيق، " +
                "حلّ تحقق Cloudflare وبوابة العمر (وسجّل الدخول إن طلب الموقع)، ثم أعد المحاولة"

        // Type badges for non-manga works (video / text) on cards.
        private val NON_MANGA_BADGES = listOf("فيديو", "نص")

        // Tag slugs verified from story-page tag chips (romance) plus the
        // manga scope used by site search. Kept short on purpose: unknown
        // slugs would silently return nothing.
        private val TAGS = arrayOf(
            "رومانسية" to "romance",
        )

        private fun encode(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}
