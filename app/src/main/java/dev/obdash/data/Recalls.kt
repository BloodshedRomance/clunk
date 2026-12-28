package dev.obdash.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

@Serializable
data class Recall(
    val campaign: String, val date: String, val part: String, val problem: String, val remedy: String,
    /** NHTSA's advice until the repair is done. */
    val doNotDrive: Boolean = false, val parkOutside: Boolean = false,
)

/** What a recall search needs. No VIN: NHTSA's open service only knows models and years. */
@Serializable data class Model(val make: String, val names: List<String>, val year: String)

/**
 * Safety recalls NHTSA lists for a model and year. Whether one covers a particular vehicle, or was already repaired there,
 * only NHTSA's own VIN page can say, so these are always shown as recalls of the model.
 */
object Recalls {
    /** Null if NHTSA has no list under any of the model's names, which is not the same as having no recalls. */
    fun find(m: Model, get: (String) -> Pair<Int, String> = ::fetch): List<Recall>? {
        fun q(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        val lists = m.names.mapNotNull { n -> val (code, body) = get("https://api.nhtsa.gov/recalls/recallsByVehicle?make=${q(m.make)}&model=${q(n)}&modelYear=${q(m.year)}")
            when (code) { 200 -> read(body); 400, 404 -> null; else -> throw IOException("The recall service answered $code") } }
        return if (lists.isEmpty()) null else lists.flatten().distinctBy { it.campaign }.sortedWith(compareByDescending<Recall> { it.doNotDrive }.thenByDescending { it.parkOutside }.thenByDescending { it.date })
    }

    fun read(body: String): List<Recall> = json.parseToJsonElement(body).jsonObject["results"]?.jsonArray.orEmpty().mapNotNull { e -> val r = e.jsonObject
        fun g(k: String) = r[k]?.jsonPrimitive?.content?.takeIf { it != "null" }?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        fun yes(k: String) = r[k]?.jsonPrimitive?.booleanOrNull == true
        // The letter after the year says what was recalled: V is vehicles; others are tires, child seats and parts sold separately.
        val c = g("NHTSACampaignNumber").take(12); if (c.getOrNull(2) != 'V') return@mapNotNull null
        val d = g("ReportReceivedDate").split('/')
        Recall(c, if (d.size == 3) "${d[2]}-${d[1]}-${d[0]}" else "", g("Component").take(120), g("Consequence").ifEmpty { g("Summary") }.take(600), g("Remedy").take(600), yes("parkIt"), yes("parkOutSide")) }

    /** The service is slow and sometimes turns a request away that it accepts a moment later, so it gets a second try. */
    private fun fetch(url: String): Pair<Int, String> {
        try { once(url).let { if (it.first in listOf(200, 400, 404)) return it } } catch (e: java.net.SocketTimeoutException) { }
        Thread.sleep(2000); return once(url)
    }

    private fun once(url: String): Pair<Int, String> {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try { c.connectTimeout = 10_000; c.readTimeout = 20_000; c.instanceFollowRedirects = false; c.setRequestProperty("Accept", "application/json"); c.setRequestProperty("User-Agent", "CLUNK/${dev.obdash.BuildConfig.VERSION_NAME} (Android app)"); val code = c.responseCode
            return code to if (code != 200) "" else c.inputStream.bufferedReader().use { r -> val b = CharArray(8192); val o = StringBuilder(); while (true) { val n = r.read(b); if (n < 0) break; o.append(b, 0, n); if (o.length > 2_000_000) throw IOException("The answer was too long") }; o.toString() }
        } finally { c.disconnect() }
    }
    /** NHTSA's answer for one vehicle. Only a person's browser may ask for it: the page keeps apps out with a reCAPTCHA. */
    fun page(vin: String) = "https://www.nhtsa.gov/recalls" + if (vin.isEmpty()) "" else "?vymm=" + URLEncoder.encode(vin, "UTF-8")
}
