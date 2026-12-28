package se.whitchurch.nordict

import okhttp3.OkHttpClient

class CaWiktionary(client: OkHttpClient, baseUrl: String = "") : Wiktionary(client, baseUrl) {
    override val shortName: String = "ca"
    override val tag: String = "WCA"
    override val lang: String = "ca"
    override val flagCode: String = "ca"
    override val sortLastWhenOnlySource: Boolean = true
}
