package se.whitchurch.nordict

import android.app.Activity
import android.app.Application
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo
import se.whitchurch.nordict.debug.DebugApp
import java.io.File
import java.util.Collections

/**
 * End-to-end Robolectric tests for incoming dictionary/reader intents: a cold
 * start via ColorDict/PROCESS_TEXT/ACTION_SEARCH opens the exact word (with the
 * singular fallback) or the search-results destination, and a combined
 * dictionary selection opens the merged page.
 *
 * The warm path (a `singleTop` lookup delivered to the running activity via
 * `onNewIntent`) shares [MainActivity.resolveAndShowLookup] with the cold start
 * and is verified on a device with `am start` while the app is open.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], instrumentedPackages = ["no.such.package.sandbox.isolation"])
class DictionaryIntentNavigationTest {

    private lateinit var app: Application
    private lateinit var server: MockWebServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private lateinit var activity: MainActivity
    private val composeRule = createEmptyComposeRule()
    private val searchQueries = Collections.synchronizedList(mutableListOf<String>())

    private lateinit var dleSearch: String
    private lateinit var estSearch: String
    private lateinit var dlePage: String
    private lateinit var estPage: String

    @Before
    fun setUp() {
        resetSnapshotManager()

        app = ApplicationProvider.getApplicationContext()
        NordictPrefs.clearBlocking(app)
        Ordboken.reset()
        setOnline()

        val fixtures = TestFixtures.requireTestdata()
        dleSearch = File(fixtures, "dle-search.json").readText()
        estSearch = File(fixtures, "est-search.json").readText()
        dlePage = File(fixtures, "dle.html").readText()
        estPage = File(fixtures, "est.html").readText()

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
                return when (path) {
                    "/frente" -> MockResponse().setBody(dlePage)
                    "/diccionario-estudiante/frente" -> MockResponse().setBody(estPage)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = OkHttpClient()
        Ordboken.getInstance(
            app,
            client,
            arrayOf(
                DleDictionary(client, server.url("/").toString().removeSuffix("/")),
                EstDictionary(
                    client,
                    server.url("/diccionario-estudiante").toString().removeSuffix("/")
                )
            )
        )
    }

    @After
    fun tearDown() {
        Ordboken.reset()
        if (::server.isInitialized) server.shutdown()
        scenario?.close()
    }

    private fun ordboken(): Ordboken = Ordboken.getInstance(app)

    // ---------- Incoming intent tests ----------

    @Test
    fun colordictIntentOpensExactWordOverPersistedView() {
        // A reader lookup must win over the persisted last view on cold start.
        ordboken().setLastView(Ordboken.Where.WORD, server.url("/cagar").toString())
        ordboken().persistBlocking()

        val activity = launchWith(
            Intent(DictionaryIntents.ACTION_COLORDICT_SEARCH)
                .setClass(app, MainActivity::class.java)
                .putExtra(DictionaryIntents.EXTRA_QUERY, "frente")
        )

        awaitCondition(message = "word frente opens") {
            ordboken().currentWord?.mTitle == "frente"
        }
        assertThat(routeOf(activity)).startsWith("word?")
        assertThat(ordboken().currentWord?.uri?.toString())
            .isEqualTo(server.url("/frente").toString())
    }

    @Test
    fun processTextIntentStripsPluralSuffix() {
        val intent = Intent(Intent.ACTION_PROCESS_TEXT).apply {
            setClass(app, MainActivity::class.java)
            type = "text/plain"
            putExtra(Intent.EXTRA_PROCESS_TEXT, "frentes")
            putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, "frentes")
            putExtra(Intent.EXTRA_TEXT, "frentes")
        }
        val activity = launchWith(intent)

        awaitCondition(message = "singular frente opens from frentes") {
            ordboken().currentWord?.mTitle == "frente"
        }
        assertThat(routeOf(activity)).startsWith("word?")
        // The plural had no exact match, so the singular fallback was searched.
        assertThat(searchQueries).contains("frentes")
        assertThat(searchQueries).contains("frente")
        assertThat(searchQueries.indexOf("frentes"))
            .isLessThan(searchQueries.indexOf("frente"))
    }

    @Test
    fun searchIntentWithoutExactMatchShowsSearchResults() {
        val activity = launchWith(
            Intent(Intent.ACTION_SEARCH)
                .setClass(app, MainActivity::class.java)
                .putExtra(SearchManager.QUERY, "zzz")
                .putExtra(Intent.EXTRA_TEXT, "zzz")
        )

        awaitCondition(message = "search destination for zzz") {
            routeOf(activity)?.startsWith("search") == true &&
                activity.navController?.currentBackStackEntry?.arguments?.getString("query") == "zzz"
        }
        // The results screen runs fullSearch for the query after no exact match.
        awaitCondition(message = "results screen runs fullSearch") {
            searchQueries.count { it == "zzz" } >= 2
        }
    }

    @Test
    fun combinedSelectionOpensMergedWord() {
        assertThat(ordboken().setCurrentDictionaries(listOf("DLE", "EST"))).isTrue()
        val activity = launchWith(
            Intent(DictionaryIntents.ACTION_COLORDICT_SEARCH)
                .setClass(app, MainActivity::class.java)
                .putExtra(DictionaryIntents.EXTRA_QUERY, "frente")
        )

        awaitCondition(message = "combined DLE+EST page opens") {
            ordboken().currentWord?.mHomonymEntries?.map { it.ref } ==
                listOf("DLE::1", "EST::1")
        }
        assertThat(routeOf(activity)).startsWith("word?")
        val sourcesJson = activity.navController
            ?.currentBackStackEntry?.arguments?.getString("sources").orEmpty()
        assertThat(MultiDict.sourcesFromJson(sourcesJson).map { it.tag })
            .containsExactly("DLE", "EST").inOrder()
    }

    @Test
    fun combinedSelectionNoMatchShowsSearchResults() {
        assertThat(ordboken().setCurrentDictionaries(listOf("DLE", "EST"))).isTrue()
        val activity = launchWith(
            Intent(DictionaryIntents.ACTION_COLORDICT_SEARCH)
                .setClass(app, MainActivity::class.java)
                .putExtra(DictionaryIntents.EXTRA_QUERY, "zzz")
        )

        awaitCondition(message = "combined no-match goes to search results") {
            routeOf(activity)?.startsWith("search") == true &&
                activity.navController?.currentBackStackEntry?.arguments?.getString("query") == "zzz"
        }
    }

    // ---------- Fixture/launch helpers ----------

    private fun launchWith(intent: Intent): MainActivity {
        scenario = ActivityScenario.launch(intent)
        return awaitActivity()
    }

    private fun awaitActivity(): MainActivity {
        awaitCondition(message = "nav host attached") {
            (trackedActivity() as? MainActivity)?.navController != null
        }
        activity = trackedActivity() as MainActivity
        return activity
    }

    private fun trackedActivity(): Activity? =
        (app as? DebugApp)?.activityTracker?.current

    private fun routeOf(activity: MainActivity): String? =
        activity.navController?.currentDestination?.route

    private fun awaitCondition(
        timeoutMs: Long = 20_000,
        message: String = "",
        condition: () -> Boolean
    ) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            runCatching { composeRule.waitForIdle() }
            runCatching { Snapshot.sendApplyNotifications() }
            shadowOf(Looper.getMainLooper()).runToEndOfTasks()
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("$message: condition not met within ${timeoutMs}ms")
    }

    @Suppress("DEPRECATION")
    private fun setOnline() {
        val connMgr = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = ShadowNetwork.newInstance(ConnectivityManager.TYPE_WIFI)
        val info = ShadowNetworkInfo.newInstance(
            android.net.NetworkInfo.DetailedState.CONNECTED,
            ConnectivityManager.TYPE_WIFI, 0, true, android.net.NetworkInfo.State.CONNECTED
        )
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(connMgr).setActiveNetworkInfo(info)
        shadowOf(connMgr).addNetwork(network, info)
        shadowOf(connMgr).setNetworkCapabilities(network, capabilities)
    }

    private fun resetSnapshotManager() {
        runCatching {
            val startedField = Class.forName("androidx.compose.ui.platform.GlobalSnapshotManager")
                .getDeclaredField("started").also { it.isAccessible = true }
            val sentField = Class.forName("androidx.compose.ui.platform.GlobalSnapshotManager")
                .getDeclaredField("sent").also { it.isAccessible = true }
            startedField.set(null, java.util.concurrent.atomic.AtomicBoolean(false))
            sentField.set(null, java.util.concurrent.atomic.AtomicBoolean(false))
            val observers = Class.forName("androidx.compose.runtime.snapshots.SnapshotKt")
                .getDeclaredField("globalWriteObservers").also { it.isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (observers.get(null) as MutableList<Any>).clear()
        }
    }
}
