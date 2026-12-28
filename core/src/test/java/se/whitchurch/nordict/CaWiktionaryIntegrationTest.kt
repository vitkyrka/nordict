package se.whitchurch.nordict

import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class CaWiktionaryIntegrationTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var dictionary: CaWiktionary

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient()
        dictionary = CaWiktionary(client, server.url("/").toString().removeSuffix("/"))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun testSuppressesOnlySourceResultsInCombinedSearches() {
        assertThat(dictionary.suppressWhenOnlySource).isTrue()
    }

    @Test
    fun testSearch() {
        val json = Goldens.fixtureText("../testdata/wca-search.json")
        server.enqueue(MockResponse().setBody(json))

        val results = dictionary.search("taula")

        assertThat(results).hasSize(10)
        assertThat(results[0].mTitle).isEqualTo("taula")
        assertThat(results[2].mTitle).isEqualTo("tauladora")
        assertThat(results[0].uri.toString()).contains("ca.m.wiktionary.org/?curid=5029")

        val request = server.takeRequest()
        assertThat(request.path).contains("/w/rest.php/v1/search/title?q=taula")
    }

    @Test
    fun testGet() {
        val html = Goldens.fixtureText("../testdata/wca/taula.html")
        server.enqueue(MockResponse().setBody(html))

        val uri = server.url("/wiki/taula")
        val word = dictionary.get(uri)

        assertThat(word).isNotNull()
        assertThat(word?.mTitle).isEqualTo("taula")
        assertThat(word?.pos).isEqualTo(Pos.NOUN)
        assertThat(word?.definitions).hasSize(7)
        assertThat(word?.definitions?.get(0)?.glosses?.get(0)?.definition)
            .isEqualTo("Moble amb una superfície i potes per recolzar o deixar coses.")
        assertThat(word?.pronunciation).isEqualTo("/ˈtaw.ɫə/ /ˈtaw.ɫa/")
        assertThat(word?.audio).isNotEmpty()
        assertThat(word?.audio?.get(0)).contains("upload.wikimedia.org")
        assertThat(word?.audio?.get(0)).endsWith(".mp3")
        assertThat(word?.mHomonymEntries).hasSize(2)
    }

    @Test
    fun testGetHomographRef() {
        val html = Goldens.fixtureText("../testdata/wca/taula.html")

        // A __ref=Verb URL resolves the Verb homograph.
        server.enqueue(MockResponse().setBody(html))
        val refUri = server.url("/wiki/taula").newBuilder()
            .addQueryParameter("__ref", "Verb")
            .build()
        val word = dictionary.get(refUri)

        assertThat(word).isNotNull()
        assertThat(word?.mTitle).isEqualTo("taula")
        assertThat(word?.pos).isEqualTo(Pos.VERB)
        assertThat(word?.definitions?.get(0)?.glosses?.get(0)?.definition)
            .contains("Tercera persona del singular")

        // A plain URL resolves the first (Nom) lemma.
        server.enqueue(MockResponse().setBody(html))
        val word2 = dictionary.get(server.url("/wiki/taula"))

        assertThat(word2).isNotNull()
        assertThat(word2?.mTitle).isEqualTo("taula")
        assertThat(word2?.pos).isEqualTo(Pos.NOUN)
        assertThat(word2?.gender).isEqualTo(Genders.FEMININE)
    }

    @Test
    fun testGetRejectsForeignHost() {
        val uri = server.url("/wiki/taula").newBuilder()
            .host("somewhere-else.example")
            .build()
        assertThat(dictionary.get(uri)).isNull()
    }
}
