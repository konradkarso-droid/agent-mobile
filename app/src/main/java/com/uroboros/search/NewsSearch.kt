package com.uroboros.search

import java.time.ZonedDateTime

internal data class SearchRoute(val publication: PublicationQuery, val source: WebFeedSource?) {
    companion object {
        private val aliases = webSources.flatMap { source -> source.aliases.map { it.lowercase() to source } }.toMap()
        private val name = aliases.keys.sortedByDescending(String::length).joinToString("|", transform = Regex::escape)
        private val named = Regex("""(?:^|\s+)(?:на|в|из|у)\s+($name)(?=$|[\s,.:!?])""", RegexOption.IGNORE_CASE)
        private val material = Regex("""^(?:материалы|статьи|публикации)\s+(?:об?|про|по)\s+""", RegexOption.IGNORE_CASE)

        fun parse(query: String, now: ZonedDateTime = ZonedDateTime.now()): SearchRoute {
            val match = named.find(query)
            val source = match?.groupValues?.get(1)?.lowercase()?.let(aliases::get)
            val subject = if (match == null) query else query.removeRange(match.range).trim(' ', ',')
                .replaceFirst(material, "")
            return SearchRoute(PublicationQuery.parse(subject, now), source)
        }

        fun startsWithSource(query: String): Boolean = named.find(query)?.range?.first == 0

        fun widen(query: String): String? {
            val match = named.find(query) ?: return null
            val broader = query.removeRange(match.range).trim(' ', ',').replaceFirst(material, "")
            return broader.takeIf(::validSearchPhrase)
        }
    }
}

internal data class NewsHeadline(val source: WebFeedSource, val article: FeedArticle, val indexed: Boolean = false)

internal fun sourcesForNews(subject: String, named: WebFeedSource? = null): List<WebFeedSource> {
    if (named != null) return listOf(named)
    if (subject.isBlank()) return webSources
    return webSources.filter { it.general || it.topics.containsMatchIn(subject) }
}

internal fun newsWords(subject: String): String = subject
    .replace(Regex("""(?<![\p{L}\p{N}_])андроид[\p{L}]*(?![\p{L}\p{N}_])""", RegexOption.IGNORE_CASE), "Android")
    .replace(Regex("""(?<![\p{L}\p{N}_])котлин[\p{L}]*(?![\p{L}\p{N}_])""", RegexOption.IGNORE_CASE), "Kotlin")

internal fun selectHeadlines(
    entries: List<NewsHeadline>, words: SearchWords, window: PublicationWindow, limit: Int,
): List<NewsHeadline> {
    val scored = entries.asSequence().filter { it.article.title.isNotBlank() && window.contains(it.article.publishedAt) }
        .map { it to words.matchingGroups(newsWords(it.article.title)).size }
        .filter { words.terms.isEmpty() || it.second > 0 }
        .sortedWith(compareByDescending<Pair<NewsHeadline, Int>> { it.second }
            .thenByDescending { it.first.article.publishedAt }.thenBy { it.first.article.url })
        .map { it.first }.toList()
    val result = mutableListOf<NewsHeadline>()
    for (differentSource in listOf(true, false)) {
        for (item in scored) {
            if (result.size >= limit) return result
            if (differentSource && result.any { it.source == item.source }) continue
            if (result.none { sameHeadline(it.article, item.article) }) result += item
        }
    }
    return result
}

private fun sameHeadline(one: FeedArticle, two: FeedArticle): Boolean {
    if (one.url == two.url || one.title.equals(two.title, ignoreCase = true)) return true
    val left = searchTerms(one.title).toSet()
    val right = searchTerms(two.title).toSet()
    if (left.filter { it.all(Char::isDigit) }.toSet() != right.filter { it.all(Char::isDigit) }.toSet()) return false
    val common = left.intersect(right).size
    // Объявленная граница для почти одинаковых заголовков из разных лент.
    return common >= 4 && common * 4 >= (left + right).size * 3
}

internal data class WebFeedSource(
    val name: String,
    val feedUrl: String,
    val articleHosts: Set<String>,
    val articlePath: Regex,
    val topics: Regex,
    val aliases: List<String>,
    val general: Boolean = false,
)

/** Редакция, лента и допустимые адреса статей задаются вместе. */
internal val webSources: List<WebFeedSource> = listOf(
    source("Интерфакс", "https://www.interfax.ru/rss", setOf("www.interfax.ru", "interfax.ru"),
        "/[a-z]+/[0-9]+/?", "политик|экономик|мир|росси", "Интерфакс", "interfax.ru", general = true),
    source("DW", "https://rss.dw.com/xml/rss-ru-all", setOf("www.dw.com", "dw.com"),
        "/ru/[^/]+/a-[0-9]+/?", "политик|экономик|мир|европ", "DW", "dw.com", general = true),
    source("РБК", "https://rssexport.rbc.ru/rbcnews/news/30/full.rss",
        setOf("www.rbc.ru", "rbc.ru", "quote.rbc.ru", "sport.rbc.ru"),
        "/(?:(?:rbcfreenews/)|(?:[a-z_-]+/[0-9]{2}/[0-9]{2}/[0-9]{4}/))[0-9a-f]{12,}/?",
        "экономик|рынок|бизнес|финанс|политик", "РБК", "rbc.ru", general = true),
    source("N+1", "https://nplus1.ru/rss", setOf("nplus1.ru"),
        "/(?:news|material|blog)/[0-9]{4}/[0-9]{2}/[0-9]{2}/[a-zA-Z0-9_-]+/?",
        "наук|космос|телескоп|физик|биологи|медицин", "N+1", "nplus1.ru", "Н+1"),
    source("Android Developers", "https://developer.android.com/blog/atom.xml", setOf("developer.android.com"),
        "/blog/posts/[a-zA-Z0-9_-]+/?", "android|андроид|kotlin|котлин|jetpack",
        "Android Developers", "developer.android.com"),
    source("iXBT", "https://www.ixbt.com/export/news/rss.xml", setOf("www.ixbt.com", "ixbt.com"),
        "/news/[0-9]{4}/[0-9]{2}/[0-9]{2}/[^/]+[.]html",
        "android|андроид|технолог|програм|разработ|софт|смартфон", "iXBT", "ixbt.com"),
)

private fun source(
    name: String, feed: String, hosts: Set<String>, path: String, topics: String,
    vararg aliases: String, general: Boolean = false,
) = WebFeedSource(name, feed, hosts, Regex(path), Regex(topics, RegexOption.IGNORE_CASE),
    aliases.toList(), general)

internal data class FeedArticle(val url: String, val title: String, val publishedAt: Long? = null)
