package se.whitchurch.nordict

import android.app.SearchManager
import android.content.Intent
import okhttp3.HttpUrl

/**
 * Entry points for dictionary lookups sent by ebook readers and other apps:
 * the ColorDict/GoldenDict API (`colordict.intent.action.SEARCH`), Aard2's
 * `aard2.lookup`, `ACTION_SEARCH`, `ACTION_PROCESS_TEXT` and `ACTION_SEND`.
 */
object DictionaryIntents {
    const val ACTION_COLORDICT_SEARCH = "colordict.intent.action.SEARCH"
    const val ACTION_AARD2_LOOKUP = "aard2.lookup"
    const val EXTRA_QUERY = "EXTRA_QUERY"

    private val READER_ACTIONS = setOf(
        ACTION_COLORDICT_SEARCH,
        ACTION_AARD2_LOOKUP,
        Intent.ACTION_SEARCH,
        Intent.ACTION_PROCESS_TEXT,
        Intent.ACTION_SEND
    )

    /**
     * The trimmed query carried by an incoming reader intent, or null when the
     * intent is not a supported lookup or carries no non-blank text. Readers
     * and APIs put the text under different extras (e.g. Librera's ACTION_SEARCH
     * sends both `SearchManager.QUERY` and `EXTRA_TEXT`), so check the
     * action-specific keys first and fall back to the shared ones.
     */
    fun queryOf(intent: Intent?): String? {
        if (intent == null) return null
        val action = intent.action ?: return null
        if (action !in READER_ACTIONS) return null
        val keys = when (action) {
            Intent.ACTION_PROCESS_TEXT -> listOf(
                Intent.EXTRA_PROCESS_TEXT,
                Intent.EXTRA_PROCESS_TEXT_READONLY,
                Intent.EXTRA_TEXT,
                EXTRA_QUERY,
                SearchManager.QUERY
            )
            Intent.ACTION_SEARCH, ACTION_AARD2_LOOKUP -> listOf(
                SearchManager.QUERY,
                EXTRA_QUERY,
                Intent.EXTRA_TEXT
            )
            ACTION_COLORDICT_SEARCH -> listOf(
                EXTRA_QUERY,
                SearchManager.QUERY,
                Intent.EXTRA_TEXT
            )
            else -> listOf(Intent.EXTRA_TEXT, EXTRA_QUERY, SearchManager.QUERY)
        }
        for (key in keys) {
            val text = extraText(intent, key)?.trim()
            if (!text.isNullOrEmpty()) return text
        }
        return null
    }

    private fun extraText(intent: Intent, key: String): String? =
        try {
            intent.getCharSequenceExtra(key)?.toString()
        } catch (e: Exception) {
            null
        }
}

/** Where an incoming reader query resolved to. */
sealed interface DictionaryLookupResult {
    /** A unique exact match in the current single dictionary. */
    data class Word(val uri: HttpUrl, val title: String) : DictionaryLookupResult

    /**
     * A unique exact match across one or more active dictionaries: open the
     * merged combined page addressed by [sources].
     */
    data class Combined(val title: String, val sources: List<CombSource>) : DictionaryLookupResult

    /** Nothing matched: show the search-results destination for the query. */
    data class NoMatch(val query: String) : DictionaryLookupResult
}

/**
 * Resolves a reader/autolink query the same way a word-page `/search/` link
 * does: under a combined multi-dictionary selection search every active
 * dictionary and open the merged page when any has a unique exact match;
 * otherwise open the current dictionary's exact match. Both paths include
 * [ExactMatch.singularCandidates] fallback so inflected forms like "casas"
 * open "casa". On a lookup failure this falls back to [NoMatch] so the search
 * results screen can show its empty/error state.
 */
fun resolveDictionaryLookup(
    rawQuery: String,
    activeDicts: List<Dictionary>,
    dictionary: Dictionary
): DictionaryLookupResult {
    val query = rawQuery.trim()
    if (query.isEmpty()) return DictionaryLookupResult.NoMatch("")
    return try {
        if (activeDicts.isNotEmpty()) {
            val (matched, sources) = MultiDict.resolveExactWithQuery(activeDicts, query)
            if (sources.isNotEmpty()) DictionaryLookupResult.Combined(matched, sources)
            else DictionaryLookupResult.NoMatch(query)
        } else {
            val results = SearchGrouping.byHeadword(dictionary.tag, dictionary.search(query))
            val exact = ExactMatch.resolveWithSearch(query, results) {
                SearchGrouping.byHeadword(dictionary.tag, dictionary.search(it))
            }
            when {
                exact == null -> DictionaryLookupResult.NoMatch(query)
                exact.sources.size > 1 ->
                    DictionaryLookupResult.Combined(exact.mTitle, exact.sources)
                else -> DictionaryLookupResult.Word(exact.uri, exact.mTitle)
            }
        }
    } catch (e: Exception) {
        DictionaryLookupResult.NoMatch(query)
    }
}
