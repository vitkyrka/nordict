package se.whitchurch.nordict

/**
 * Groups a single dictionary's search results by headword. Dictionaries that
 * ship several homograph articles as separate autocomplete entries (the
 * diccionari.cat family: GDLC, DIDAC, CA-ES, CA-EN) return one result per
 * article; the search list should show one entry per headword ("sec") whose
 * [SearchResult.sources] carry every article page so opening it fetches and
 * stacks all of them.
 *
 * Entries are matched case-insensitively like [MultiDict.mergeSearch], the
 * first-seen order and casing are kept, and sources are deduplicated by
 * dictionary tag + URL. A headword with a single page keeps its plain
 * source-less [SearchResult], so ordinary single-page lookups stay on the
 * normal single-dictionary path (and already-grouped results are left
 * untouched).
 */
object SearchGrouping {
    fun byHeadword(tag: String, results: List<SearchResult>): List<SearchResult> {
        if (results.size <= 1) return results

        class Group(
            val title: String,
            var summary: String,
            val uri: okhttp3.HttpUrl
        ) {
            val dicts = LinkedHashSet<String>()
            val sources = ArrayList<CombSource>()
            private val seenSources = HashSet<String>()
            var hadSources = false

            fun addSource(source: CombSource) {
                val key = source.tag + "\u0000" + source.uri
                if (!seenSources.add(key)) {
                    val existing = sources.indexOfFirst {
                        it.tag == source.tag && it.uri == source.uri
                    }
                    if (existing >= 0 && sources[existing].summary.isBlank() &&
                        source.summary.isNotBlank()
                    ) {
                        sources[existing] = sources[existing].copy(summary = source.summary)
                    }
                    return
                }
                sources.add(source)
            }

            fun addResult(result: SearchResult) {
                dicts.addAll(result.dicts)
                if (result.sources.isNotEmpty()) {
                    hadSources = true
                    result.sources.forEach { addSource(it) }
                } else {
                    addSource(CombSource(tag, result.uri, result.mSummary))
                }
                if (summary.isBlank() && result.mSummary.isNotBlank()) {
                    summary = result.mSummary
                }
            }

            fun toResult(): SearchResult {
                val kept = if (hadSources || sources.size > 1) sources.toList() else emptyList()
                return SearchResult(title, summary, uri, dicts.toList(), kept)
            }
        }

        val groups = LinkedHashMap<String, Group>()
        for (result in results) {
            val key = result.mTitle.lowercase()
            val group = groups[key] ?: Group(result.mTitle, result.mSummary, result.uri).also {
                groups[key] = it
            }
            group.addResult(result)
        }
        return groups.values.map { it.toResult() }
    }
}
