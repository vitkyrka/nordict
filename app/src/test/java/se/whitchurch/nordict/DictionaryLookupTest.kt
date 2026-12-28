package se.whitchurch.nordict

import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.Collections

/**
 * Resolution behind a reader/autolink query: an exact match (or a singular
 * fallback for inflected forms) opens the word, under a combined selection the
 * matching dictionaries merge into one page, and anything else lands on the
 * search-results destination. Runs on a plain JVM against a MockWebServer, no
 * Android/Compose involved.
 */
class DictionaryLookupTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var dle: DleDictionary
    private lateinit var est: EstDictionary
    private lateinit var dleSearch: String
    private lateinit var estSearch: String
    private val searchQueries = Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun setUp() {
        dleSearch = TestFixtures.fixtureText("../testdata/dle-search.json")
        estSearch = TestFixtures.fixtureText("../testdata/est-search.json")
        searchQueries.clear()

        server = MockWebServer()
        server.start()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val path = url.encodedPath
                val q = url.queryParameter("q").orEmpty()
                if (path == "/srv/keys" || path == "/diccionario-estudiante/srv/keys") {
                    searchQueries.add(q)
                    return when {
                        q != "frente" -> MockResponse().setBody("[]")
                        path.startsWith("/diccionario-estudiante/") ->
                            MockResponse().setBody(estSearch)
                        else -> MockResponse().setBody(dleSearch)
                    }
                }
                return MockResponse().setResponseCode(404)
            }
        }

        client = OkHttpClient()
        val root = server.url("/").toString().removeSuffix("/")
        dle = DleDictionary(client, root)
        est = EstDictionary(client, "$root/diccionario-estudiante")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun exactMatchOpensTheWord() {
        val result = resolveDictionaryLookup("frente", emptyList(), dle)

        assertThat(result).isInstanceOf(DictionaryLookupResult.Word::class.java)
        val word = result as DictionaryLookupResult.Word
        assertThat(word.title).isEqualTo("frente")
        assertThat(word.uri.toString()).isEqualTo(server.url("/frente").toString())
    }

    @Test
    fun inflectedFormFallsBackToTheSingular() {
        val result = resolveDictionaryLookup("frentes", emptyList(), dle)

        assertThat(result).isInstanceOf(DictionaryLookupResult.Word::class.java)
        assertThat((result as DictionaryLookupResult.Word).title).isEqualTo("frente")
        // The raw form is searched first, then the singular candidates in order
        // ("frent", "frente"), so the real headword is the last lookup.
        assertThat(searchQueries.first()).isEqualTo("frentes")
        assertThat(searchQueries.last()).isEqualTo("frente")
    }

    @Test
    fun noMatchFallsThroughToTheSearchResults() {
        val result = resolveDictionaryLookup("zzz", emptyList(), dle)

        assertThat(result).isEqualTo(DictionaryLookupResult.NoMatch("zzz"))
    }

    @Test
    fun blankQueryIsNoMatch() {
        assertThat(resolveDictionaryLookup("   ", emptyList(), dle))
            .isEqualTo(DictionaryLookupResult.NoMatch(""))
    }

    @Test
    fun combinedSelectionMergesTheMatchingDictionaries() {
        val result = resolveDictionaryLookup("frente", listOf(dle, est), dle)

        assertThat(result).isInstanceOf(DictionaryLookupResult.Combined::class.java)
        val combined = result as DictionaryLookupResult.Combined
        assertThat(combined.title).isEqualTo("frente")
        assertThat(combined.sources.map { it.tag }).containsExactly("DLE", "EST").inOrder()
        assertThat(combined.sources.map { it.uri.toString() })
            .containsExactly(
                server.url("/frente").toString(),
                server.url("/diccionario-estudiante/frente").toString()
            ).inOrder()
    }

    @Test
    fun combinedSelectionWithoutMatchShowsSearchResults() {
        assertThat(resolveDictionaryLookup("zzz", listOf(dle, est), dle))
            .isEqualTo(DictionaryLookupResult.NoMatch("zzz"))
    }

    @Test
    fun combinedCatalanSelectionStillResolvesWcaOnlyAutolinks() {
        fun dict(tag: String, sortLast: Boolean, vararg words: String) = object : Dictionary(client) {
            override val tag = tag
            override val flagCode = "ca"
            override val lang = "ca"
            override val sortLastWhenOnlySource = sortLast
            override fun search(query: String): List<SearchResult> =
                if (words.any { it.equals(query, ignoreCase = true) })
                    listOf(SearchResult(query, "", server.url("/$tag/$query")))
                else emptyList()
            override fun fullSearch(query: String) = search(query)
            override fun get(uri: okhttp3.HttpUrl): Word? = null
        }
        val wca = dict("WCA", true, "taulaven", "taulas", "taula")
        val gdlc = dict("GDLC", false, "taula")

        // WCA-only conjugated form still resolves an autolink under WCA+GDLC.
        val wcaOnly = resolveDictionaryLookup("taulaven", listOf(wca, gdlc), wca)
            as DictionaryLookupResult.Combined
        assertThat(wcaOnly.title).isEqualTo("taulaven")
        assertThat(wcaOnly.sources.map { it.tag }).containsExactly("WCA")
        // Shared word keeps both dictionaries.
        val shared = resolveDictionaryLookup("taula", listOf(wca, gdlc), wca)
            as DictionaryLookupResult.Combined
        assertThat(shared.title).isEqualTo("taula")
        assertThat(shared.sources.map { it.tag }).containsExactly("WCA", "GDLC").inOrder()
        // With WCA as the only enabled dictionary its own forms resolve too.
        val word = resolveDictionaryLookup("taulaven", emptyList(), wca)
            as DictionaryLookupResult.Word
        assertThat(word.title).isEqualTo("taulaven")
    }
}
