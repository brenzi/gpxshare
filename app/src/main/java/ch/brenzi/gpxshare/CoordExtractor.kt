package ch.brenzi.gpxshare

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject

data class ExtractedCoord(
    val lat: Double,
    val lon: Double,
    val name: String,
    val source: String,
    val viaApi: Boolean = false
)

object CoordExtractor {

    private const val TAG = "GPXShare"

    // Master extraction: tries all strategies on the shared text
    fun extract(text: String): ExtractedCoord? {
        // 1. Try to find raw coordinates directly in the text (covers iOverlander shares)
        val rawCoords = extractRawCoords(text)

        // 2. Find all URLs in the text
        val urls = extractUrls(text)

        // 3. Try URL-based extraction for each URL
        for (url in urls) {
            val result = extractFromUrl(url, text)
            if (result != null) return result
        }

        // 4. Try geo: URIs
        val geoResult = extractFromGeoUri(text)
        if (geoResult != null) return geoResult

        // 4b. Try google.navigation: URIs (Google Maps turn-by-turn)
        val navResult = extractFromGoogleNavUri(text)
        if (navResult != null) return navResult

        // 5. Fall back to raw coordinates found in step 1
        if (rawCoords != null) {
            val name = extractNameFromText(text) ?: "Destination"
            return ExtractedCoord(rawCoords.first, rawCoords.second, name, "coordinates in text")
        }

        return null
    }

    // ── URL finding ─────────────────────────────────────────────────

    private fun extractUrls(text: String): List<String> {
        val pattern = Regex("""https?://[^\s<>"{}|\\^`\[\]]+""")
        return pattern.findAll(text).map { it.value.trimEnd(',', '.', ')', ']') }.toList()
    }

    // ── URL-based extraction ────────────────────────────────────────

    private fun extractFromUrl(url: String, fullText: String): ExtractedCoord? {
        return when {
            isGoogleMapsUrl(url) -> extractFromGoogleMaps(url)
            isPark4NightUrl(url) -> extractFromPark4Night(url)
            isIOverlanderUrl(url) -> extractFromIOverlander(url, fullText)
            else -> {
                Log.d(TAG, "extractFromUrl: generic URL -> $url")
                extractFromGenericUrl(url)
            }
        }
    }

    // ── Google Maps ─────────────────────────────────────────────────

    private fun isGoogleMapsUrl(url: String): Boolean {
        return url.contains("google.com/maps") ||
               url.contains("maps.google.") ||
               url.contains("goo.gl/maps") ||
               url.contains("maps.app.goo.gl")
    }

    private fun extractFromGoogleMaps(url: String): ExtractedCoord? {
        // Resolve short URLs to get the full URL
        val resolvedUrl = if (url.contains("goo.gl")) resolveRedirects(url) else url
        Log.d(TAG, "extractFromGoogleMaps: url=$url resolved=$resolvedUrl")

        // Try multiple coordinate patterns on the resolved URL
        val coords = extractCoordsFromGoogleUrl(resolvedUrl)
        if (coords != null) {
            val name = extractPlaceNameFromGoogleUrl(resolvedUrl) ?: "Google Maps"
            return ExtractedCoord(coords.first, coords.second, name, "Google Maps")
        }

        // If the resolved URL still doesn't have coords, try fetching the page
        // and looking for coords in meta tags or embedded data
        val pageCoords = fetchAndExtractCoords(resolvedUrl)
        if (pageCoords != null) {
            val name = extractPlaceNameFromGoogleUrl(resolvedUrl) ?: "Google Maps"
            return ExtractedCoord(pageCoords.first, pageCoords.second, name, "Google Maps (page)")
        }

        // Place-ID-only links (…/place/NAME/data=…!1s0x…, with no /@ and no
        // !3d!4d) carry no coordinates in the URL or the HTML — Google fetches
        // them via a later XHR. Resolve the place name/address via the Places API.
        val placeName = extractPlaceNameFromGoogleUrl(resolvedUrl)
        if (placeName != null) {
            val apiCoords = resolveViaPlacesApi(placeName)
            if (apiCoords != null) {
                return ExtractedCoord(apiCoords.first, apiCoords.second, placeName, "Places API", viaApi = true)
            }
        }

        return null
    }

    // Resolve a place name/address to coordinates via Google's Places API
    // (Find Place from Text). Requires BuildConfig.MAPS_API_KEY (set
    // MAPS_API_KEY in local.properties). Used only for place-ID-only Google
    // Maps links, whose coordinates are in neither the URL nor the page HTML.
    private fun resolveViaPlacesApi(query: String): Pair<Double, Double>? {
        val key = BuildConfig.MAPS_API_KEY
        if (key.isBlank()) {
            Log.w(TAG, "Places API key not set (MAPS_API_KEY in local.properties); cannot resolve '$query'")
            return null
        }
        return try {
            val input = URLEncoder.encode(query, "UTF-8")
            val api = "https://maps.googleapis.com/maps/api/place/findplacefromtext/json" +
                "?input=$input&inputtype=textquery&fields=geometry&key=$key"
            val root = JSONObject(fetchPage(api, 100000))
            val status = root.optString("status")
            val candidates = root.optJSONArray("candidates")
            if (status == "OK" && candidates != null && candidates.length() > 0) {
                val loc = candidates.getJSONObject(0)
                    .getJSONObject("geometry").getJSONObject("location")
                Log.d(TAG, "resolveViaPlacesApi: '$query' -> ${loc.getDouble("lat")},${loc.getDouble("lng")}")
                Pair(loc.getDouble("lat"), loc.getDouble("lng"))
            } else {
                Log.w(TAG, "resolveViaPlacesApi: status=$status for '$query'")
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "resolveViaPlacesApi: failed for '$query'", e)
            null
        }
    }

    private fun extractCoordsFromGoogleUrl(url: String): Pair<Double, Double>? {
        // Pattern: /@LAT,LON
        Regex("""/@(-?\d+\.\d+),(-?\d+\.\d+)""").find(url)?.let {
            return Pair(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
        }

        // Pattern: ?q=LAT,LON or &q=LAT,LON
        Regex("""[?&]q=(-?\d+\.\d+),(-?\d+\.\d+)""").find(url)?.let {
            return Pair(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
        }

        // Pattern: ?ll=LAT,LON
        Regex("""[?&]ll=(-?\d+\.\d+),(-?\d+\.\d+)""").find(url)?.let {
            return Pair(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
        }

        // Pattern: destination=LAT,LON (directions)
        Regex("""destination=(-?\d+\.\d+),(-?\d+\.\d+)""").find(url)?.let {
            return Pair(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
        }

        // Pattern: !3dLAT!4dLON (data parameter)
        Regex("""!3d(-?\d+\.\d+)!4d(-?\d+\.\d+)""").find(url)?.let {
            return Pair(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
        }

        // Pattern: center=LAT,LON
        Regex("""center=(-?\d+\.\d+),(-?\d+\.\d+)""").find(url)?.let {
            return Pair(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
        }

        // Pattern: /maps/search/LAT,LON — some share links resolve to a search
        // whose query is the raw coordinate (the ',' may be followed by a '+'
        // that url-encodes a space).
        Regex("""/search/(-?\d+\.\d+),\+?(-?\d+\.\d+)""").find(url)?.let {
            return Pair(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
        }

        return null
    }

    private fun extractPlaceNameFromGoogleUrl(url: String): String? {
        // /maps/place/PLACE_NAME/@...
        Regex("""/maps/place/([^/@]+)""").find(url)?.let {
            return it.groupValues[1]
                .replace("+", " ")
                .replace("%20", " ")
                .let { name -> java.net.URLDecoder.decode(name, "UTF-8") }
                .take(80)
        }
        return null
    }

    // ── Park4Night ──────────────────────────────────────────────────

    private fun isPark4NightUrl(url: String): Boolean {
        return url.contains("park4night.com")
    }

    private fun extractFromPark4Night(url: String): ExtractedCoord? {
        // Fetch the page and look for the Google Maps directions link
        // which contains: destination=LAT,LON
        try {
            val html = fetchPage(url, 200000)

            // Look for: google.com/maps/dir/?api=1&destination=LAT,LON
            Regex("""destination=(-?\d+\.\d+),(-?\d+\.\d+)""").find(html)?.let {
                val lat = it.groupValues[1].toDouble()
                val lon = it.groupValues[2].toDouble()

                // Try to extract the place name from the page title or heading
                val name = Regex("""<h1[^>]*>(.*?)</h1>""")
                    .find(html)?.groupValues?.get(1)
                    ?.replace(Regex("<[^>]+>"), "")
                    ?.trim()
                    ?.take(80)
                    ?: "Park4Night"

                return ExtractedCoord(lat, lon, name, "Park4Night")
            }

            // Fallback: look for raw coords displayed on the page
            // Pattern like: 46.7228, 2.4877 (lat, lng)
            Regex("""(-?\d+\.\d{3,}),\s*(-?\d+\.\d{3,})\s*\(lat""")
                .find(html)?.let {
                    val lat = it.groupValues[1].toDouble()
                    val lon = it.groupValues[2].toDouble()
                    return ExtractedCoord(lat, lon, "Park4Night", "Park4Night (page coords)")
                }

            Log.w(TAG, "park4night: fetched ${html.length} bytes but no coord pattern matched: $url")
        } catch (e: Exception) {
            Log.w(TAG, "park4night: extraction failed for $url", e)
        }
        return null
    }

    // ── iOverlander ─────────────────────────────────────────────────

    private fun isIOverlanderUrl(url: String): Boolean {
        return url.contains("ioverlander.com")
    }

    private fun extractFromIOverlander(url: String, fullText: String): ExtractedCoord? {
        // iOverlander shares include coordinates in the text body, e.g.:
        // "Vierzon bosque\nhttps://ioverlander.com/places/...\n47.25226, 2.05705"
        // Extract the name (text before the URL) and coords (after the URL)

        val name = extractNameFromText(fullText) ?: "iOverlander"

        // Look for coords in the full shared text
        val coords = extractRawCoords(fullText)
        if (coords != null) {
            return ExtractedCoord(coords.first, coords.second, name, "iOverlander")
        }

        // If no coords in text, try fetching the page (may require login)
        try {
            val html = fetchPage(url, 200000)
            // Look for coordinates in page meta tags or embedded JSON
            Regex(""""latitude"\s*:\s*(-?\d+\.\d+)\s*,\s*"longitude"\s*:\s*(-?\d+\.\d+)""")
                .find(html)?.let {
                    return ExtractedCoord(
                        it.groupValues[1].toDouble(),
                        it.groupValues[2].toDouble(),
                        name, "iOverlander (page)"
                    )
                }
            Log.w(TAG, "iOverlander: fetched ${html.length} bytes but no coord pattern matched: $url")
        } catch (e: Exception) {
            Log.w(TAG, "iOverlander: page fetch failed for $url", e)
        }

        return null
    }

    // ── Generic URL (try fetching and parsing) ──────────────────────

    private fun extractFromGenericUrl(url: String): ExtractedCoord? {
        val resolved = resolveRedirects(url)
        val coords = extractCoordsFromGoogleUrl(resolved)  // reuse Google patterns
        if (coords != null) {
            return ExtractedCoord(coords.first, coords.second, "Destination", "URL: $resolved")
        }
        return null
    }

    // ── geo: URI ────────────────────────────────────────────────────

    private fun extractFromGeoUri(text: String): ExtractedCoord? {
        val geoIdx = text.indexOf("geo:")
        if (geoIdx < 0) return null
        val geoPart = text.substring(geoIdx)

        // Form: geo:0,0?q=LAT,LON(Label) — center is 0,0 placeholder; real
        // coords live in the q= parameter. Prefer q= when present.
        Regex("""[?&]q=(-?\d+\.\d+),(-?\d+\.\d+)""").find(geoPart)?.let {
            return ExtractedCoord(
                it.groupValues[1].toDouble(),
                it.groupValues[2].toDouble(),
                "Destination", "geo: URI (q)"
            )
        }

        // Form: geo:LAT,LON
        Regex("""geo:(-?\d+\.\d+),(-?\d+\.\d+)""").find(geoPart)?.let {
            return ExtractedCoord(
                it.groupValues[1].toDouble(),
                it.groupValues[2].toDouble(),
                "Destination", "geo: URI"
            )
        }
        return null
    }

    // ── google.navigation: URI ─────────────────────────────────────

    private fun extractFromGoogleNavUri(text: String): ExtractedCoord? {
        val idx = text.indexOf("google.navigation:")
        if (idx < 0) return null
        val part = text.substring(idx)

        // google.navigation:q=LAT,LON  (turn-by-turn; q= may be first param
        // right after the colon, or after &)
        Regex("""(?:^|([&:]))q=(-?\d+\.\d+),(-?\d+\.\d+)""").find(part)?.let {
            return ExtractedCoord(
                it.groupValues[2].toDouble(),
                it.groupValues[3].toDouble(),
                "Destination", "google.navigation: URI"
            )
        }
        return null
    }

    // ── Raw coordinate extraction ───────────────────────────────────

    private fun extractRawCoords(text: String): Pair<Double, Double>? {
        // Match patterns like: 47.25226, 2.05705 or 47.25226,2.05705
        // Must look like valid lat/lon (lat: -90..90, lon: -180..180)
        val pattern = Regex("""(-?\d{1,3}\.\d{3,})\s*,\s*(-?\d{1,3}\.\d{3,})""")

        for (match in pattern.findAll(text)) {
            val lat = match.groupValues[1].toDoubleOrNull() ?: continue
            val lon = match.groupValues[2].toDoubleOrNull() ?: continue

            // Validate ranges
            if (lat in -90.0..90.0 && lon in -180.0..180.0) {
                return Pair(lat, lon)
            }
        }
        return null
    }

    // ── Name extraction from shared text ────────────────────────────

    private fun extractNameFromText(text: String): String? {
        // Take the first non-URL, non-coordinate, non-empty line as the name
        val lines = text.lines()
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isNotEmpty() &&
                !trimmed.startsWith("http") &&
                !trimmed.matches(Regex("""-?\d+\.\d+\s*,\s*-?\d+\.\d+.*""")) &&
                trimmed.length >= 2
            ) {
                return trimmed.take(80)
            }
        }
        return null
    }

    // ── HTTP helpers ────────────────────────────────────────────────

    private fun resolveRedirects(url: String): String {
        try {
            var currentUrl = url
            var redirects = 0
            while (redirects < 8) {
                val conn = URL(currentUrl).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                setBrowserHeaders(conn)
                conn.connect()

                val code = conn.responseCode
                Log.d(TAG, "resolveRedirects: $currentUrl -> HTTP $code")
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: break
                    currentUrl = if (location.startsWith("http")) {
                        location
                    } else {
                        // Relative redirect
                        URL(URL(currentUrl), location).toString()
                    }
                    conn.disconnect()
                    redirects++
                } else {
                    conn.disconnect()
                    break
                }
            }
            Log.d(TAG, "resolveRedirects: resolved to: $currentUrl (after $redirects redirects)")
            return currentUrl
        } catch (e: Exception) {
            Log.w(TAG, "resolveRedirects: failed for $url, returning original", e)
            return url
        }
    }

    // Set headers mimicking Chrome so Google and other CDNs serve the real
    // page content instead of consent walls or 404s.
    private fun setBrowserHeaders(conn: HttpURLConnection) {
        conn.setRequestProperty("User-Agent",
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36")
        conn.setRequestProperty("Accept",
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8")
        conn.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en-US;q=0.8,en;q=0.7")
        conn.setRequestProperty("Sec-Fetch-Dest", "document")
        conn.setRequestProperty("Sec-Fetch-Mode", "navigate")
        conn.setRequestProperty("Sec-Fetch-Site", "cross-site")
        conn.setRequestProperty("Upgrade-Insecure-Requests", "1")
    }

    private fun fetchPage(url: String, maxBytes: Int): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        setBrowserHeaders(conn)
        conn.connect()

        val code = conn.responseCode
        if (code !in 200..299) {
            Log.w(TAG, "fetchPage: HTTP $code for $url (maxBytes=$maxBytes)")
        }
        val stream = conn.inputStream
        val buffer = ByteArray(maxBytes)
        var totalRead = 0
        while (totalRead < maxBytes) {
            val read = stream.read(buffer, totalRead, maxBytes - totalRead)
            if (read == -1) break
            totalRead += read
        }
        stream.close()
        conn.disconnect()
        return String(buffer, 0, totalRead, Charsets.UTF_8)
    }

    // ── Fetch page and extract coords from meta/content ─────────────

    private fun fetchAndExtractCoords(url: String): Pair<Double, Double>? {
        try {
            val html = fetchPage(url, 200000)

            // og:latitude / og:longitude meta tags
            val ogLat = Regex("""og:latitude["']\s+content=["'](-?\d+\.\d+)""").find(html)
            val ogLon = Regex("""og:longitude["']\s+content=["'](-?\d+\.\d+)""").find(html)
            if (ogLat != null && ogLon != null) {
                return Pair(
                    ogLat.groupValues[1].toDouble(),
                    ogLon.groupValues[1].toDouble()
                )
            }

            // Any coordinate-looking pair in the HTML
            Regex("""destination=(-?\d+\.\d+),(-?\d+\.\d+)""").find(html)?.let {
                return Pair(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
            }

            Regex("""!3d(-?\d+\.\d+)!4d(-?\d+\.\d+)""").find(html)?.let {
                return Pair(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
            }

            // NB: we deliberately do NOT scrape the SPA map-camera center here.
            // When a link can't be resolved to a place, Google centers the map on
            // the requester's IP location, so that value is a plausible-but-wrong
            // fallback (e.g. a coordinate in the user's own country). Better to
            // return null and let the caller retry.
            Log.w(TAG, "fetchAndExtractCoords: fetched ${html.length} bytes but no coord pattern matched: $url")
        } catch (e: Exception) {
            Log.w(TAG, "fetchAndExtractCoords: failed for $url", e)
        }
        return null
    }
}
