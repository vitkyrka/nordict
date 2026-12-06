package se.whitchurch.nordict

import com.google.gson.Gson
import com.google.gson.GsonBuilder

/**
 * The JSON schema the Dart-injected WebView renderer and the desktop CLI consume.
 *
 * These data classes mirror the shape of the committed golden fixtures in
 * `testdata/dle/` (the `.json` files there; also produced by the app's
 * `gson.toJson(word)` path, minus the transient/UI fields). Field order is
 * significant: Gson serializes in declaration order, and the golden fixtures
 * are byte-for-byte comparisons.
 *
 * Renaming or reordering a field here requires updating `testdata/dle/`, the
 * `renderer.js`, and `renderer.test.js` in sync (see AGENTS.md).
 */
object WordJson {
    val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    data class WordData(
        val mTitle: String,
        val mSlug: String,
        val summary: String,
        val uri: String,
        val definitions: List<DefinitionData>,
        val idioms: List<IdiomData>,
        val xrefs: List<String>,
        val conjugation: String = "",
        val participle: String = "",
        val etymology: String = "",
        val pronunciation: String = "",
        val rawHeadword: String = "",
        val dictionary: String = "",
        val audio: List<String> = emptyList()
    )

    data class DefinitionData(
        val glosses: List<GlossData>,
        val domain: String = "",
        val geo: String = "",
        val plev: String = "",
        val register: String = "",
        val synonyms: List<SynonymData> = emptyList(),
        val antonyms: List<String> = emptyList(),
        val senseNumber: String = ""
    )

    data class SynonymData(
        val text: String,
        val href: String = "",
        val plev: String = "",
        val note: String = "",
        val group: String = ""
    )

    data class GlossData(
        val definition: String,
        val headword: String,
        val grammar: String,
        val gender: String,
        val examples: List<String>,
        val senseNumber: String = "",
        val domain: String = "",
        val geo: String = "",
        val register: String = ""
    )

    data class IdiomData(
        val idiom: String,
        val glosses: List<GlossData>,
        val domain: String = "",
        val geo: String = "",
        val plev: String = "",
        val register: String = "",
        val senseNumber: String = ""
    )

    data class SearchResultData(
        val mTitle: String,
        val mSummary: String,
        val uri: String,
        // The ordered tags of the dictionaries that produced this result;
        // empty for ordinary single-dictionary searches.
        val dicts: List<String> = emptyList()
    )

    fun Word.Gloss.toData(): GlossData {
        return GlossData(
            definition = definition,
            headword = headword,
            grammar = grammar,
            gender = gender,
            examples = examples,
            senseNumber = senseNumber,
            domain = domain,
            geo = geo,
            register = register
        )
    }

    fun toJson(words: List<Word>): String = gson.toJson(words.map { it.toWordData() })

    fun searchJson(results: List<SearchResult>): String = gson.toJson(results.map { it.toSearchResultData() })
}

/** Maps a parsed [SearchResult] onto the shared search-result JSON schema. */
fun SearchResult.toSearchResultData(): WordJson.SearchResultData {
    return WordJson.SearchResultData(
        mTitle = mTitle,
        mSummary = mSummary,
        uri = uri.toString(),
        dicts = dicts
    )
}

/** Maps a parsed [Word] onto the shared golden JSON schema. */
fun Word.toWordData(): WordJson.WordData {
    return WordJson.run {
        WordJson.WordData(
            mTitle = mTitle,
            mSlug = mSlug,
            summary = summary,
            uri = uri.toString(),
            conjugation = conjugation,
            participle = participle,
            etymology = etymology,
            pronunciation = pronunciation,
            rawHeadword = rawHeadword,
            dictionary = dictionary,
            audio = audio,
            definitions = definitions.map { def ->
                WordJson.DefinitionData(
                    glosses = def.glosses.map { it.toData() },
                    domain = def.domain,
                    geo = def.geo,
                    plev = def.plev,
                    register = def.register,
                    synonyms = def.synonyms.map {
                        WordJson.SynonymData(it.text, it.href, it.plev, it.note, it.group)
                    },
                    antonyms = def.antonyms,
                    senseNumber = def.senseNumber
                )
            },
            idioms = idioms.map { idiom ->
                WordJson.IdiomData(
                    idiom = idiom.idiom,
                    glosses = idiom.glosses.map { it.toData() },
                    domain = idiom.domain,
                    geo = idiom.geo,
                    plev = idiom.plev,
                    register = idiom.register,
                    senseNumber = idiom.senseNumber
                )
            },
            xrefs = xrefs
        )
    }
}