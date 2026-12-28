package se.whitchurch.nordict

import com.google.common.truth.Truth.assertThat
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Test
import java.io.File

/**
 * Pure-JVM golden tests for the Wiktionary parser. Maps parsed `Word`s
 * through the exact same `WordJson.toWordData()` mapping the desktop CLI
 * emits, so the app, the CLI, and the test suite all agree on one schema.
 *
 * The fixture is the French Wiktionary mobile page for "table"
 * (fr.m.wiktionary.org), which yields two homograph entries: the `Nom
 * commun` lemma (with gender, domain/register markers, examples) and the
 * `Forme de verbe` lemma. Pronunciation + audio and the etymology live in
 * their own sections and are attached to each lemma.
 */
class WiktionaryParserTest {

    private fun assertGolden(words: List<Word>, jsonPath: String) {
        Goldens.assertGolden(words.map { it.toWordData() }, jsonPath, Array<WordJson.WordData>::class.java)
    }

    private fun httpUrl(url: String): HttpUrl = url.toHttpUrlOrNull()!!

    @Test
    fun testParseTable() {
        val htmlFile = Goldens.fixture("../testdata/wfr/table.html")
        val page = htmlFile.readText()
        val uri = httpUrl("https://fr.m.wiktionary.org/wiki/table")
        val words = WiktionaryParser.parse(page, uri, "WFR", "fr")

        // Two homographs: Nom commun + Forme de verbe.
        assertThat(words).hasSize(2)
        val word = words[0]

        assertThat(word.mTitle).isEqualTo("table")
        assertThat(word.rawHeadword).isEqualTo("table")
        assertThat(word.pronunciation).isEqualTo("\\tabl\\")
        assertThat(word.etymology).contains("Du latin")
        assertThat(word.audio).isNotEmpty()
        assertThat(word.audio[0]).contains("mp3")

        // Gender from the lemma's span.ligne-de-forme.
        assertThat(word.gender).isEqualTo(Genders.FEMININE)
        assertThat(word.definitions).hasSize(13)
        assertThat(word.definitions[0].pos).isEqualTo("Nom commun")
        assertThat(word.definitions[0].grammar).isEqualTo("Nom commun")
        assertThat(word.definitions[0].glosses[0].gender).isEqualTo(Genders.FEMININE)

        // Domain marker from span.term.
        val def0 = word.definitions[0]
        assertThat(def0.domain).isEqualTo("Mobilier")
        assertThat(def0.glosses[0].definition).contains("Surface plane de bois")
        // The "(Mobilier)" prefix is stripped from the gloss.
        assertThat(def0.glosses[0].definition).doesNotContain("(Mobilier)")
        assertThat(def0.glosses[0].examples).isNotEmpty()
        assertThat(def0.glosses[0].examples[0]).contains("cueilleurs")

        // Register marker from span.emploi.
        val def1 = word.definitions[1]
        assertThat(def1.register).isEqualTo("En particulier")
        assertThat(def1.glosses[0].definition).startsWith("Table à manger")

        // Homograph refs: each lemma resolves via its __ref.
        assertThat(word.xrefs).containsExactly("fr-nom-1")
        assertThat(word.uri.toString()).doesNotContain("__ref")
        assertThat(words[1].xrefs).containsExactly("fr-flex-verb-1")
        assertThat(words[1].uri.toString())
            .isEqualTo("https://fr.m.wiktionary.org/wiki/table?__ref=fr-flex-verb-1")
        assertThat(words[1].definitions).isNotEmpty()
        assertThat(words[1].definitions[0].glosses[0].definition)
            .isEqualTo("Première personne du singulier du présent de l’indicatif de tabler.")

        // Every page word carries the full renderable entry list (page order,
        // itself included) so the renderer can draw all entries in one page.
        for (w in words) {
            assertThat(w.mHomonymEntries).hasSize(2)
            assertThat(w.mHomonymEntries.map { it.mTitle }).containsExactly("table", "table").inOrder()
            assertThat(w.mHomonymEntries.map { it.ref })
                .containsExactly("fr-nom-1", "fr-flex-verb-1").inOrder()
        }
        assertThat(word.mHomonymEntries[0].definitions).hasSize(13)
        assertThat(word.mHomonymEntries[1].definitions[0].glosses[0].definition)
            .isEqualTo("Première personne du singulier du présent de l’indicatif de tabler.")

        assertGolden(words, "../testdata/wfr/table.json")
    }

    @Test
    fun testParseCatalanTaula() {
        val page = Goldens.fixtureText("../testdata/wca/taula.html")
        val uri = httpUrl("https://ca.m.wiktionary.org/wiki/taula")
        val words = WiktionaryParser.parse(page, uri, "WCA", "ca")

        // Two Catalan entries on the page: Nom and Verb.
        assertThat(words).hasSize(2)
        val word = words[0]

        assertThat(word.mTitle).isEqualTo("taula")
        assertThat(word.rawHeadword).isEqualTo("taula")
        assertThat(word.pronunciation).isEqualTo("/ˈtaw.ɫə/")
        assertThat(word.etymology).startsWith("Del llatí")
        assertThat(word.etymology).endsWith("segle XIII.")
        assertThat(word.audio).containsExactly(
            "https://upload.wikimedia.org/wikipedia/commons/transcoded/1/18/" +
                "LL-Q7026_%28cat%29-Unjoanqualsevol-taula.wav/" +
                "LL-Q7026_%28cat%29-Unjoanqualsevol-taula.wav.mp3"
        )
        assertThat(word.gender).isEqualTo(Genders.FEMININE)
        assertThat(word.pos).isEqualTo(Pos.NOUN)

        assertThat(word.definitions).hasSize(7)
        assertThat(word.definitions[0].pos).isEqualTo("Nom")
        assertThat(word.definitions[0].grammar).isEqualTo("Nom")
        assertThat(word.definitions[0].glosses[0].gender).isEqualTo(Genders.FEMININE)
        assertThat(word.definitions[0].glosses[0].definition)
            .isEqualTo("Moble amb una superfície i potes per recolzar o deixar coses.")
        assertThat(word.definitions[2].glosses[0].examples)
            .containsExactly("taula de multiplicar, taula periòdica")
        assertThat(word.definitions[3].glosses[0].examples)
            .containsExactly("taula de planxar.")

        // The Catalan ib-content topic marker is carried as domain and
        // stripped from the gloss.
        val computing = word.definitions[4]
        assertThat(computing.domain).isEqualTo("informàtica")
        assertThat(computing.glosses[0].definition).startsWith("Cadascuna de les")
        assertThat(computing.glosses[0].definition).doesNotContain("(informàtica")

        assertThat(word.xrefs).containsExactly("Nom")
        assertThat(word.uri.toString()).doesNotContain("__ref")

        val verb = words[1]
        assertThat(verb.pos).isEqualTo(Pos.VERB)
        assertThat(verb.xrefs).containsExactly("Verb")
        assertThat(verb.uri.toString())
            .isEqualTo("https://ca.m.wiktionary.org/wiki/taula?__ref=Verb")
        assertThat(verb.definitions).hasSize(2)
        assertThat(verb.definitions[0].glosses[0].definition)
            .contains("Tercera persona del singular")
        assertThat(verb.audio).isEqualTo(word.audio)

        for (w in words) {
            assertThat(w.mHomonymEntries).hasSize(2)
            assertThat(w.mHomonymEntries.map { it.ref }).containsExactly("Nom", "Verb").inOrder()
        }

        assertGolden(words, "../testdata/wca/taula.json")
    }


    private fun catalanTestPage(word: String, metadata: String, defs: String): String = """
        <html><body>
        <h1 id="section_0">$word</h1>
        <div id="bodyContent"><div class="mw-parser-output">
        <section>
        <div class="mw-heading"><h2 id="Català">Català</h2></div>
        <dl><dd>$metadata</dd></dl>
        $defs
        </section>
        </div></div>
        </body></html>
    """.trimIndent()

    private fun catalanTestDef(
        heading: String,
        headwordHtml: String,
        definitions: List<String>
    ): String = """
        <section>
        <h3 id="$heading">$heading</h3>
        <p><strong class="Latn headword">$headwordHtml</strong></p>
        <ol>${definitions.joinToString("") { "<li>$it</li>" }}</ol>
        </section>
    """.trimIndent()

    private fun parseCatalanTestPage(
        word: String,
        metadata: String,
        defs: String
    ): List<Word> {
        val page = catalanTestPage(word, metadata, defs)
        val uri = httpUrl("https://ca.m.wiktionary.org/wiki/$word")
        return WiktionaryParser.parse(page, uri, "WCA", "ca")
    }

    @Test
    fun testParseCatalanPronunciationsMatchedByLemma() {
        val metadata = """
            <ul><li><span style="font-weight: bold;">Pronúncia</span><sup><a>(i)</a></sup>: (vendre)</li></ul>
            <dl><dd><table><tbody>
            <tr><td>Oriental:</td><td>central <span class="IPA">/ˈbɛ.nən/</span></td></tr>
            <tr><td></td><td>balear <span class="IPA">/ˈvə.nən/</span></td></tr>
            <tr><td>Occidental:</td><td><span class="IPA">/ˈbe.nen/</span></td></tr>
            </tbody></table></dd></dl>
            <ul><li><span style="font-weight: bold;">Pronúncia</span><sup><a>(i)</a></sup>: (venir)</li></ul>
            <dl><dd><table><tbody>
            <tr><td>Oriental:</td><td>central <span class="IPA">/ˈbe.nən/</span></td></tr>
            <tr><td>Occidental:</td><td><span class="IPA">/ˈbe.nen/</span></td></tr>
            </tbody></table></dd></dl>
        """.trimIndent()
        val defs = catalanTestDef(
            "Verb", "venen ( infinitiu <b>vendre</b> )",
            listOf("Tercera persona del plural del present d'indicatiu de vendre.")
        ) + catalanTestDef(
            "Verb", "venen ( infinitiu <b>venir</b> )",
            listOf("Tercera persona del plural del present d'indicatiu de venir.")
        )

        val words = parseCatalanTestPage("venen", metadata, defs)

        assertThat(words).hasSize(2)
        assertThat(words[0].pronunciation).isEqualTo("/ˈbɛ.nən/")
        assertThat(words[1].pronunciation).isEqualTo("/ˈbe.nən/")
    }

    @Test
    fun testParseCatalanPronunciationsMatchedByPos() {
        val metadata = """
            <ul><li><span style="font-weight: bold;">Pronúncia</span><sup><a>(i)</a></sup>: (adjectiu)</li></ul>
            <dl><dd><table><tbody>
            <tr><td>Oriental:</td><td>central <span class="IPA">/ˈsɛk/</span></td></tr>
            <tr><td>Occidental:</td><td><span class="IPA">/ˈsek/</span></td></tr>
            </tbody></table></dd></dl>
            <ul>
            <li><span style="font-weight: bold;">Pronúncia</span><sup><a>(i)</a></sup>: (nom) <span class="IPA">/ˈsek/</span></li>
            <li><span style="font-weight: bold;">Pronúncia</span><sup><a>(i)</a></sup>: (verb) <span class="IPA">/ˈsɛk/</span></li>
            </ul>
        """.trimIndent()
        val defs = catalanTestDef("Adjectiu", "sec m.", listOf("Sense humitat.")) +
            catalanTestDef("Nom", "sec m.", listOf("Senyal deixat per un doblec.")) +
            catalanTestDef("Verb", "sec", listOf("Primera persona del singular de seure."))

        val words = parseCatalanTestPage("sec", metadata, defs)

        assertThat(words.map { it.pronunciation })
            .containsExactly("/ˈsɛk/", "/ˈsek/", "/ˈsɛk/").inOrder()
    }

    @Test
    fun testParseCatalanMultiplePosLabelsSharePronunciation() {
        val metadata = """
            <ul><li><span style="font-weight: bold;">Pronúncia</span><sup><a>(i)</a></sup>: (adjectiu, adverbi)</li></ul>
            <dl><dd><table><tbody>
            <tr><td>Oriental:</td><td>central <span class="IPA">/ˈnɛt/</span></td></tr>
            <tr><td>Occidental:</td><td><span class="IPA">/ˈnet/</span></td></tr>
            </tbody></table></dd></dl>
            <ul>
            <li><span style="font-weight: bold;">Pronúncia</span><sup><a>(i)</a></sup>: (nom) <span class="IPA">/ˈnet/</span></li>
            </ul>
        """.trimIndent()
        val defs = catalanTestDef("Adjectiu", "net m.", listOf("Sense brutícia.")) +
            catalanTestDef("Adverbi", "net", listOf("Netament.")) +
            catalanTestDef("Nom", "net m.", listOf("Fill del fill."))

        val words = parseCatalanTestPage("net", metadata, defs)

        assertThat(words.map { it.pronunciation })
            .containsExactly("/ˈnɛt/", "/ˈnɛt/", "/ˈnet/").inOrder()
    }

    @Test
    fun testParseCatalanPronunciationsFallbackIncludesLabels() {
        val metadata = """
            <ul>
            <li><span style="font-weight: bold;">Pronúncia</span>: (adjectiu) <span class="IPA">/ˈa/</span></li>
            <li><span style="font-weight: bold;">Pronúncia</span>: (nom) <span class="IPA">/ˈb/</span></li>
            </ul>
        """.trimIndent()
        val defs = catalanTestDef("Verb", "foo", listOf("Fer alguna cosa."))

        val words = parseCatalanTestPage("foo", metadata, defs)

        assertThat(words).hasSize(1)
        assertThat(words[0].pronunciation)
            .isEqualTo("adjectiu: /ˈa/; nom: /ˈb/")
    }

    @Test
    fun testParseCatalanSearch() {
        val body = Goldens.fixtureText("../testdata/wca-search.json")

        val results = WiktionaryParser.parseSearch(body, "ca") { id, title ->
            httpUrl("https://ca.m.wiktionary.org/?curid=$id")
        }

        assertThat(results).hasSize(10)
        assertThat(results[0].mTitle).isEqualTo("taula")
        assertThat(results[0].uri.toString())
            .isEqualTo("https://ca.m.wiktionary.org/?curid=5029")
        assertThat(results[2].mTitle).isEqualTo("tauladora")
    }

    @Test
    fun testParseSearch() {
        val body = Goldens.fixtureText("../testdata/wfr-search.json")

        val results = WiktionaryParser.parseSearch(body, "fr") { id, title ->
            httpUrl("https://fr.m.wiktionary.org/?curid=$id")
        }

        assertThat(results).hasSize(10)
        assertThat(results[0].mTitle).isEqualTo("table")
        assertThat(results[0].uri.toString())
            .isEqualTo("https://fr.m.wiktionary.org/?curid=774")
        assertThat(results[1].mTitle).isEqualTo("tableau")
    }

    @Test
    fun testParseSearchToleratesNonObjectBodies() {
        val results = WiktionaryParser.parseSearch("not json", "fr") { id, title ->
            httpUrl("https://fr.m.wiktionary.org/?curid=$id")
        }

        assertThat(results).isEmpty()
    }
}