package se.whitchurch.nordict

import android.content.Intent
import android.os.Looper
import android.webkit.WebView
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * ImagePicker renders the actual picker UI by loading the JS-built HTML at
 * [GSTATIC_SERVER] via `loadDataWithBaseURL`, not by keeping the raw Google
 * Images results page on screen.
 *
 * The Compose migration regressed this when `pushPickerHtml` was turned into
 * a no-op, so the picker was never displayed and `blockNetworkImage` stayed
 * `true` forever. `toDataURL()` needs the thumbnails (host-relative
 * `/images?q=tbn:...`, resolved against the gstatic base) to be same-origin,
 * otherwise the canvas is tainted and selecting images throws SecurityError.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ImagePickerTest {

    private lateinit var scenario: ActivityScenario<ImagePicker>

    @After
    fun tearDown() {
        Ordboken.reset()
        if (::scenario.isInitialized) scenario.close()
        ImagePickerWebViewHolder.current = null
    }

    private fun pumpMainLooper() {
        runCatching { Snapshot.sendApplyNotifications() }
        shadowOf(Looper.getMainLooper()).runToEndOfTasks()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun awaitWebView(): WebView {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val start = System.currentTimeMillis()
        while (ImagePickerWebViewHolder.current == null && System.currentTimeMillis() - start < 15_000) {
            pumpMainLooper()
            Thread.sleep(20)
        }
        return ImagePickerWebViewHolder.current ?: run {
            val fallback = WebView(app)
            ImagePickerWebViewHolder.current = fallback
            fallback
        }
    }

    @Test
    fun pushPickerHtmlRendersThePickerAtTheGstaticBaseWithThePickScript() {
        scenario = ActivityScenario.launch(ImagePicker::class.java)
        val webView = awaitWebView()

        scenario.onActivity { activity ->
            activity.WcmJsObject().pushPickerHtml("<html><body><img src=\"/images?q=tbn:x\"></body></html>")
        }
        pumpMainLooper()

        val load = shadowOf(webView).lastLoadDataWithBaseURL
        assertThat(load).isNotNull()
        assertThat(load.baseUrl).isEqualTo(GSTATIC_SERVER)
        // The picker document re-includes imagepicker.js so toggle/update work.
        assertThat(load.data).contains("<script>")
        assertThat(load.data).contains("getPickerHtml")
        assertThat(load.data).contains("toDataURL")
        assertThat(load.data).contains("src=\"/images?q=tbn:x\"")
        assertThat(load.mimeType).isEqualTo("text/html")
        assertThat(load.encoding).isEqualTo("UTF-8")
    }

    @Test
    fun imageSearchQueryAppendsLanguageNameInThatLanguage() {
        assertThat(imageSearchQuery("cama", "ca")).isEqualTo("cama català")
        assertThat(imageSearchQuery("casa", "es")).isEqualTo("casa español")
        assertThat(imageSearchQuery("table", "fr")).isEqualTo("table français")
        assertThat(imageSearchQuery("mesa", "pt")).isEqualTo("mesa português")
        assertThat(imageSearchQuery("hus", "se")).isEqualTo("hus svenska")
        assertThat(imageSearchQuery("hus", "dk")).isEqualTo("hus dansk")
        // Already suffixed: leave untouched rather than doubling it.
        assertThat(imageSearchQuery("cama català", "ca")).isEqualTo("cama català")
        assertThat(imageSearchQuery("  cama  ", "ca")).isEqualTo("cama català")
        assertThat(imageSearchQuery("", "ca")).isEqualTo("català")
        assertThat(imageSearchQuery("word", "xx")).isEqualTo("word")
    }

    @Test
    fun imageSearchUrlUsesGoogleComHlAndLanguageName() {
        assertThat(imageSearchUrl("cama", "ca"))
            .isEqualTo("https://www.google.com/search?tbm=isch&hl=ca&q=cama%20catal%C3%A0")
        // App lang codes are not Google hl codes for Swedish/Danish.
        assertThat(imageSearchUrl("hus", "se"))
            .isEqualTo("https://www.google.com/search?tbm=isch&hl=sv&q=hus%20svenska")
        assertThat(imageSearchUrl("hus", "dk"))
            .isEqualTo("https://www.google.com/search?tbm=isch&hl=da&q=hus%20dansk")
    }

    @Test
    fun catalanDictionaryLoadsGoogleSearchWithCatalanLanguageName() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        assertThat(Ordboken.getInstance(app).setLanguage("ca")).isTrue()
        scenario = ActivityScenario.launch<ImagePicker>(
            Intent(app, ImagePicker::class.java).putExtra(Intent.EXTRA_TEXT, "cama")
        )
        val webView = awaitWebView()
        assertThat(shadowOf(webView).lastLoadedUrl)
            .isEqualTo("https://www.google.com/search?tbm=isch&hl=ca&q=cama%20catal%C3%A0")
    }

    @Test
    fun pageFinishedOnGstaticUnblocksNetworkImages() {
        scenario = ActivityScenario.launch(ImagePicker::class.java)
        val webView = awaitWebView()
        assertThat(webView.settings.blockNetworkImage).isTrue()

        scenario.onActivity {
            webView.webViewClient.onPageFinished(webView, GSTATIC_SERVER)
        }
        pumpMainLooper()

        assertThat(webView.settings.blockNetworkImage).isFalse()
    }
}