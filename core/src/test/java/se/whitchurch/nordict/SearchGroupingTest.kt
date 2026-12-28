package se.whitchurch.nordict

import com.google.common.truth.Truth.assertThat
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Test

class SearchGroupingTest {

    private fun url(path: String) = "https://www.diccionari.cat$path".toHttpUrl()

    @Test
    fun groupsHomographsByHeadwordAndCarriesEveryArticlePage() {
        val results = listOf(
            SearchResult("sec", "", url("/GDLC/sec1")),
            SearchResult("sec", "", url("/GDLC/sec2")),
            SearchResult("sec", "", url("/GDLC/sec3")),
            SearchResult("barra-sec", "", url("/GDLC/barra-sec"))
        )

        val grouped = SearchGrouping.byHeadword("GDLC", results)

        assertThat(grouped.map { it.mTitle }).containsExactly("sec", "barra-sec").inOrder()
        assertThat(grouped[0].uri).isEqualTo(url("/GDLC/sec1"))
        assertThat(grouped[0].sources.map { it.uri }).containsExactly(
            url("/GDLC/sec1"), url("/GDLC/sec2"), url("/GDLC/sec3")
        ).inOrder()
        assertThat(grouped[0].sources.map { it.tag }).containsExactly("GDLC", "GDLC", "GDLC").inOrder()
        // A single-page headword keeps the plain source-less result.
        assertThat(grouped[1].sources).isEmpty()
    }

    @Test
    fun groupsCaseInsensitivelyKeepingFirstCasingAndNonBlankSummary() {
        val results = listOf(
            SearchResult("Cap", "", url("/cap1")),
            SearchResult("cap", "first definition", url("/cap2"))
        )

        val grouped = SearchGrouping.byHeadword("GDLC", results)

        assertThat(grouped).hasSize(1)
        assertThat(grouped[0].mTitle).isEqualTo("Cap")
        assertThat(grouped[0].mSummary).isEqualTo("first definition")
        assertThat(grouped[0].sources).hasSize(2)
    }

    @Test
    fun leavesSingleResultAndAlreadyGroupedResultsUntouched() {
        val single = SearchResult("sec", "", url("/GDLC/sec1"))
        assertThat(SearchGrouping.byHeadword("GDLC", listOf(single)))
            .containsExactly(single)

        val grouped = SearchResult(
            "sec", "", url("/GDLC/sec1"),
            sources = listOf(
                CombSource("GDLC", url("/GDLC/sec1")),
                CombSource("GDLC", url("/GDLC/sec2"))
            )
        )
        val again = SearchGrouping.byHeadword("GDLC", listOf(grouped))
        assertThat(again).hasSize(1)
        assertThat(again[0].sources).isEqualTo(grouped.sources)
    }
}
