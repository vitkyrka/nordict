package se.whitchurch.nordict

import android.app.SearchManager
import android.content.Intent
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Query extraction for the dictionary/reader intents Nordict accepts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DictionaryIntentsTest {

    @Test
    fun colordictUsesExtraQuery() {
        val intent = Intent(DictionaryIntents.ACTION_COLORDICT_SEARCH)
            .putExtra(DictionaryIntents.EXTRA_QUERY, "  frente  ")
        assertThat(DictionaryIntents.queryOf(intent)).isEqualTo("frente")
    }

    @Test
    fun processTextUsesProcessTextExtrasAndFallsBackToExtraText() {
        val editable = Intent(Intent.ACTION_PROCESS_TEXT).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_PROCESS_TEXT, "casa")
        }
        assertThat(DictionaryIntents.queryOf(editable)).isEqualTo("casa")

        val readOnly = Intent(Intent.ACTION_PROCESS_TEXT).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, "mesa")
        }
        assertThat(DictionaryIntents.queryOf(readOnly)).isEqualTo("mesa")

        val legacy = Intent(Intent.ACTION_PROCESS_TEXT).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "table")
        }
        assertThat(DictionaryIntents.queryOf(legacy)).isEqualTo("table")
    }

    @Test
    fun searchIntentReadsSearchManagerQueryOrExtraText() {
        val librera = Intent(Intent.ACTION_SEARCH).apply {
            putExtra(SearchManager.QUERY, "frente")
            putExtra(Intent.EXTRA_TEXT, "frente")
        }
        assertThat(DictionaryIntents.queryOf(librera)).isEqualTo("frente")

        val extraOnly = Intent(Intent.ACTION_SEARCH)
            .putExtra(Intent.EXTRA_TEXT, "mesa")
        assertThat(DictionaryIntents.queryOf(extraOnly)).isEqualTo("mesa")
    }

    @Test
    fun shareIntentReadsExtraText() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "table")
        }
        assertThat(DictionaryIntents.queryOf(intent)).isEqualTo("table")
    }

    @Test
    fun aard2LookupReadsQuery() {
        val byQuery = Intent(DictionaryIntents.ACTION_AARD2_LOOKUP)
            .putExtra(SearchManager.QUERY, "hus")
        assertThat(DictionaryIntents.queryOf(byQuery)).isEqualTo("hus")

        val byExtra = Intent(DictionaryIntents.ACTION_AARD2_LOOKUP)
            .putExtra(DictionaryIntents.EXTRA_QUERY, "kutter")
        assertThat(DictionaryIntents.queryOf(byExtra)).isEqualTo("kutter")
    }

    @Test
    fun ignoresUnrelatedBlankAndMissingIntents() {
        assertThat(DictionaryIntents.queryOf(null)).isNull()
        assertThat(
            DictionaryIntents.queryOf(Intent(Intent.ACTION_VIEW))
        ).isNull()
        assertThat(
            DictionaryIntents.queryOf(
                Intent(DictionaryIntents.ACTION_COLORDICT_SEARCH)
                    .putExtra(DictionaryIntents.EXTRA_QUERY, "   ")
            )
        ).isNull()
        assertThat(
            DictionaryIntents.queryOf(Intent(Intent.ACTION_SEND).apply { type = "text/plain" })
        ).isNull()
    }
}
