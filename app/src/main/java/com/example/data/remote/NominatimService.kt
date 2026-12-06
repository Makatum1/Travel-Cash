package com.example.data.remote

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import com.example.BuildConfig
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class NominatimPlaceSuggestion(
    val displayName: String,
    val shortPlaceName: String,
    val country: String,
    val cityOrTown: String,
    val latitude: Double,
    val longitude: Double,
    val euclideanDistance: Double?,
    val distanceKm: Double?,
    val formattedAddress: String = "",
    val isLocalityOrCity: Boolean = false
) {
    /**
     * Devuelve la dirección formateada limpia (sin el nombre del lugar).
     * Si no hay dirección formateada (o es idéntica al nombre), devuelve cadena vacía.
     */
    fun resolveFormattedAddress(): String {
        val trimmedAddress = formattedAddress.trim()
        val trimmedName = shortPlaceName.trim()
        if (trimmedAddress.isNotBlank() && !trimmedAddress.equals(trimmedName, ignoreCase = true)) {
            return trimmedAddress
        }
        val trimmedDisplay = displayName.trim()
        return when {
            trimmedName.isNotBlank() && trimmedDisplay.startsWith(trimmedName, ignoreCase = true) -> {
                val after = trimmedDisplay.substring(trimmedName.length).trim()
                after.removePrefix(",").trim()
            }
            trimmedName.isNotBlank() && trimmedDisplay.equals(trimmedName, ignoreCase = true) -> ""
            else -> trimmedDisplay
        }
    }
}

object NominatimService {

    /**
     * Comprueba si un fragmento representa un descriptor de dirección (ej. "Bajo", "s/n", "12", "1º A"),
     * para evitar asignarlo erróneamente como título de Lugar.
     */
    fun isAddressFragment(str: String): Boolean {
        val lower = str.trim().lowercase(java.util.Locale.ROOT)
        if (lower.isEmpty()) return true
        if (lower.matches(Regex("^(bajo|s/n|sn|piso|planta|ático|atico|entreplanta|entresuelo|local|nave|puerta|bloque|escalera|esc|km\\.?\\s*\\d+).*"))) return true
        if (lower.matches(Regex("^[0-9]+[a-zA-Zºª\\s\\-/]*$"))) return true
        return false
    }

    private fun isStreetName(candidate: String, street: String): Boolean {
        val c = candidate.trim()
        val s = street.trim()
        if (c.isBlank() || s.isBlank()) return false
        return c.equals(s, ignoreCase = true) ||
                s.startsWith(c, ignoreCase = true) ||
                c.startsWith(s, ignoreCase = true)
    }

    /**
     * Extrae de forma limpia y exclusiva el Nombre/Título del sitio (POI) para el campo Lugar,
     * asegurando que NUNCA se asigne la dirección completa, ni "Bajo", ni números de portal como título.
     */
    fun extractPlaceTitle(
        rawName: String,
        firstSegment: String,
        fullAddress: String,
        query: String,
        street: String = "",
        city: String = ""
    ): String {
        val cleanRaw = rawName.trim()
        val cleanFirst = firstSegment.trim()
        val cleanQuery = query.trim()
        val cleanStreet = street.trim()
        val cleanCity = city.trim()

        // 1. Intentar con el campo específico de nombre (name, title, POI) si no es fragmento de dirección ni la calle
        if (cleanRaw.isNotBlank() && !isAddressFragment(cleanRaw) && !isStreetName(cleanRaw, cleanStreet) && !cleanRaw.equals(cleanCity, ignoreCase = true)) {
            return cleanRaw
        }

        // 2. Si el texto viene concatenado con la dirección (ej. 'Camping Huttopia, Calle Mayor 1...'),
        // extraer la primera parte antes de la coma (siempre que no sea 'Bajo', número de portal ni la calle)
        if (cleanFirst.isNotBlank() && !isAddressFragment(cleanFirst) && !isStreetName(cleanFirst, cleanStreet) && !cleanFirst.equals(cleanCity, ignoreCase = true)) {
            return cleanFirst
        }

        // 3. Si la búsqueda del usuario (ej. 'peregrinus dezae' o 'camping huttopia') es un nombre propio y aparece en el texto completo
        if (cleanQuery.isNotBlank() && !isAddressFragment(cleanQuery) && cleanQuery.length >= 3) {
            val queryWords = cleanQuery.split(" ").filter { it.length > 2 }
            if (queryWords.isNotEmpty() && queryWords.any { fullAddress.contains(it, ignoreCase = true) }) {
                if (cleanFirst.isNotBlank() && !isAddressFragment(cleanFirst) && !isStreetName(cleanFirst, cleanStreet)) {
                    return cleanFirst
                }
                return cleanQuery.split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
            }
        }

        // 4. Si la consulta era un nombre de lugar buscado (no fragmento de dirección)
        if (cleanQuery.isNotBlank() && !isAddressFragment(cleanQuery) && cleanQuery.length >= 3) {
            return cleanQuery.split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
        }

        // 5. Si rawName o firstSegment existen aunque no sean POIs independientes
        if (cleanRaw.isNotBlank() && !isAddressFragment(cleanRaw)) {
            return cleanRaw
        }
        if (cleanFirst.isNotBlank() && !isAddressFragment(cleanFirst)) {
            return cleanFirst
        }

        // 6. Si hay nombre de vía / calle (ej. "Rúa Rosalía de Castro, 12")
        if (cleanStreet.isNotBlank()) {
            return cleanStreet
        }

        // 7. Si hay ciudad o localidad
        if (cleanCity.isNotBlank()) {
            return cleanCity
        }

        // 8. Fallback de último recurso
        return cleanQuery.ifBlank { "Lugar" }
    }

    /**
     * Extrae la dirección formateada excluyendo el título del lugar para no duplicar datos.
     */
    fun extractFormattedAddress(displayName: String, placeTitle: String, fullAddress: String = ""): String {
        val title = placeTitle.trim()
        val raw = if (fullAddress.isNotBlank()) fullAddress.trim() else displayName.trim()
        if (title.isBlank()) return raw

        return when {
            raw.startsWith(title, ignoreCase = true) -> {
                val remaining = raw.substring(title.length).trim()
                remaining.removePrefix(",").trim()
            }
            raw.equals(title, ignoreCase = true) -> ""
            displayName.startsWith(title, ignoreCase = true) -> {
                val remaining = displayName.substring(title.length).trim()
                remaining.removePrefix(",").trim()
            }
            raw.contains(",") && !raw.equals(title, ignoreCase = true) -> {
                val first = raw.substringBefore(",").trim()
                if (first.equals(title, ignoreCase = true)) {
                    raw.substringAfter(",").trim()
                } else {
                    raw
                }
            }
            else -> raw
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    private data class CachedSearchEntry(
        val timestampMs: Long,
        val results: List<NominatimPlaceSuggestion>
    )

    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private val searchCache = LinkedHashMap<String, CachedSearchEntry>(32, 0.75f, true)

    @Volatile
    var primaryProvider: PlaceSearchProvider = GeoapifyPlaceProvider(
        apiKeyProvider = { BuildConfig.GEOAPIFY_API_KEY },
        client = client
    )

    @Volatile
    var fallbackProvider: PlaceSearchProvider = object : PlaceSearchProvider {
        override val providerName: String = "Geocoder+Nominatim"

        override suspend fun searchPlaces(
            query: String,
            userLat: Double?,
            userLon: Double?,
            limit: Int,
            language: String,
            context: Context?
        ): List<NominatimPlaceSuggestion> = searchWithFallbackInternal(query, userLat, userLon, context)

        override suspend fun reverseGeocode(
            lat: Double,
            lon: Double,
            language: String,
            context: Context?
        ): Pair<String, String>? = reverseWithNominatimInternal(lat, lon, language)
    }

    fun clearSearchCache() {
        synchronized(searchCache) {
            searchCache.clear()
        }
    }

    /**
     * Busca ubicaciones usando el proveedor principal configurado (Geoapify por defecto)
     * con caché en memoria y respaldo automático a Geocoder nativo + OpenStreetMap Nominatim.
     */
    suspend fun searchPlacesByProximity(
        query: String,
        userLat: Double?,
        userLon: Double?,
        context: Context? = null
    ): List<NominatimPlaceSuggestion> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.length < 2) return@withContext emptyList()

        val langTag = java.util.Locale.getDefault().language.ifBlank { "es" }
        val cacheKey = buildString {
            append(cleanQuery.lowercase(java.util.Locale.ROOT))
            append('|').append(langTag)
            append('|').append(userLat?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "none")
            append('|').append(userLon?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "none")
        }

        val now = System.currentTimeMillis()
        synchronized(searchCache) {
            val cached = searchCache[cacheKey]
            if (cached != null && (now - cached.timestampMs) <= CACHE_TTL_MS) {
                return@withContext cached.results
            }
        }

        val primaryResults = runCatching {
            primaryProvider.searchPlaces(
                query = cleanQuery,
                userLat = userLat,
                userLon = userLon,
                limit = 15,
                language = langTag,
                context = context
            )
        }.getOrDefault(emptyList())

        val combined = if (primaryResults.size >= 5) {
            primaryResults
        } else {
            val fallbackResults = runCatching {
                fallbackProvider.searchPlaces(
                    query = cleanQuery,
                    userLat = userLat,
                    userLon = userLon,
                    limit = 20,
                    language = langTag,
                    context = context
                )
            }.getOrDefault(emptyList())
            val merged = mutableListOf<NominatimPlaceSuggestion>()
            val seen = mutableSetOf<String>()
            for (item in (primaryResults + fallbackResults)) {
                val key = String.format(java.util.Locale.US, "%.3f,%.3f", item.latitude, item.longitude)
                if (seen.add(key)) merged.add(item)
            }
            merged
        }

        val sorted = rankSuggestions(combined, cleanQuery, userLat, userLon)

        if (sorted.isNotEmpty()) {
            synchronized(searchCache) {
                if (searchCache.size >= 50) {
                    val firstKey = searchCache.entries.firstOrNull()?.key
                    if (firstKey != null) searchCache.remove(firstKey)
                }
                searchCache[cacheKey] = CachedSearchEntry(now, sorted)
            }
        }
        sorted
    }

    @Suppress("DEPRECATION")
    private suspend fun searchWithFallbackInternal(
        query: String,
        userLat: Double?,
        userLon: Double?,
        context: Context? = null
    ): List<NominatimPlaceSuggestion> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.length < 2) return@withContext emptyList()

        val list = mutableListOf<NominatimPlaceSuggestion>()
        val seenCoords = mutableSetOf<String>()

        // 1. Intentar primero con Android Geocoder nativo (Google Maps / Google Location Services)
        if (context != null) {
            try {
                val geocoder = android.location.Geocoder(context, java.util.Locale.getDefault())
                val addresses = mutableListOf<android.location.Address>()

                // Búsqueda con prioridad en proximidad geográfica si hay GPS disponible
                if (userLat != null && userLon != null) {
                    val delta = 1.0 // ~110 km
                    val localResults = geocoder.getFromLocationName(
                        cleanQuery, 10,
                        userLat - delta, userLon - delta,
                        userLat + delta, userLon + delta
                    )
                    if (!localResults.isNullOrEmpty()) {
                        addresses.addAll(localResults)
                    }
                }

                // Búsqueda global para comercios, monumentos o ciudades más lejanas
                val globalResults = geocoder.getFromLocationName(cleanQuery, 10)
                if (!globalResults.isNullOrEmpty()) {
                    addresses.addAll(globalResults)
                }

                for (addr in addresses) {
                    val lat = addr.latitude
                    val lon = addr.longitude
                    val key = String.format(java.util.Locale.US, "%.3f,%.3f", lat, lon)
                    if (!seenCoords.add(key)) continue

                    val feature = addr.featureName.orEmpty().trim()
                    val thoroughfare = addr.thoroughfare.orEmpty().trim()
                    val subThoroughfare = addr.subThoroughfare.orEmpty().trim()
                    val locality = (addr.locality ?: addr.subAdminArea ?: addr.adminArea ?: "").trim()
                    val country = addr.countryName.orEmpty().trim()
                    val fullLine0 = addr.getAddressLine(0).orEmpty().trim()
                    val allLines = (0..addr.maxAddressLineIndex)
                        .mapNotNull { addr.getAddressLine(it)?.trim() }
                        .filter { it.isNotBlank() }
                    val fullAddress = if (allLines.isNotEmpty()) allLines.joinToString(", ") else fullLine0.ifBlank {
                        listOf(thoroughfare, subThoroughfare, locality, country).filter { it.isNotBlank() }.joinToString(", ")
                    }

                    val firstSegment = fullLine0.substringBefore(",").trim()
                    val streetWithNumber = when {
                        thoroughfare.isNotBlank() && subThoroughfare.isNotBlank() -> "$thoroughfare, $subThoroughfare"
                        thoroughfare.isNotBlank() -> thoroughfare
                        else -> ""
                    }

                    val placeTitle = extractPlaceTitle(
                        rawName = feature,
                        firstSegment = firstSegment,
                        fullAddress = fullAddress,
                        query = cleanQuery,
                        street = streetWithNumber,
                        city = locality
                    )

                    val addressOnly = extractFormattedAddress(fullAddress, placeTitle, fullAddress)

                    val euclid = if (userLat != null && userLon != null) {
                        sqrt((lat - userLat).pow(2.0) + (lon - userLon).pow(2.0))
                    } else null

                    val distKm = if (userLat != null && userLon != null) {
                        haversineKm(userLat, userLon, lat, lon)
                    } else null

                    list.add(
                        NominatimPlaceSuggestion(
                            displayName = fullAddress,
                            shortPlaceName = placeTitle,
                            country = country,
                            cityOrTown = locality,
                            latitude = lat,
                            longitude = lon,
                            euclideanDistance = euclid,
                            distanceKm = distKm,
                            formattedAddress = addressOnly
                        )
                    )
                }
            } catch (_: Exception) {}
        }

        // 2. Complemento con OpenStreetMap Nominatim (con bounded=0 para no excluir resultados lejanos)
        try {
            val langTag = java.util.Locale.getDefault().language.ifBlank { "es" }
            val urlBuilder = "https://nominatim.openstreetmap.org/search".toHttpUrlOrNull()
                ?.newBuilder()
                ?.addQueryParameter("q", cleanQuery)
                ?.addQueryParameter("format", "jsonv2")
                ?.addQueryParameter("addressdetails", "1")
                ?.addQueryParameter("limit", "20")
                ?.addQueryParameter("accept-language", langTag)
                ?: return@withContext list

            if (userLat != null && userLon != null) {
                val leftLon = userLon - 0.5
                val topLat = userLat + 0.5
                val rightLon = userLon + 0.5
                val bottomLat = userLat - 0.5
                urlBuilder.addQueryParameter("viewbox", "$leftLon,$topLat,$rightLon,$bottomLat")
                urlBuilder.addQueryParameter("bounded", "0")
            }

            val request = Request.Builder()
                .url(urlBuilder.build())
                .header("User-Agent", "TravelCashAndroidApp/1.0 ($langTag; GestorGastosViajes)")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val bodyStr = response.body?.string()
                    if (!bodyStr.isNullOrBlank()) {
                        val array = JSONArray(bodyStr)
                        for (i in 0 until array.length()) {
                            val obj = array.optJSONObject(i) ?: continue
                            val lat = obj.optString("lat").toDoubleOrNull() ?: continue
                            val lon = obj.optString("lon").toDoubleOrNull() ?: continue
                            val key = String.format(java.util.Locale.US, "%.3f,%.3f", lat, lon)
                            if (!seenCoords.add(key)) continue

                            val displayName = obj.optString("display_name", "").trim()
                            val nameProp = obj.optString("name", "").trim()
                            val addr = obj.optJSONObject("address")
                            val country = addr?.optString("country", "")?.trim() ?: ""
                            val city = (addr?.optString("city")
                                ?.takeIf { it.isNotBlank() }
                                ?: addr?.optString("town")?.takeIf { it.isNotBlank() }
                                ?: addr?.optString("village")?.takeIf { it.isNotBlank() }
                                ?: addr?.optString("municipality")?.takeIf { it.isNotBlank() }
                                ?: "").trim()
                            val road = addr?.optString("road", "")?.trim() ?: ""
                            val houseNumber = addr?.optString("house_number", "")?.trim() ?: ""
                            val streetWithNumber = when {
                                road.isNotBlank() && houseNumber.isNotBlank() -> "$road, $houseNumber"
                                road.isNotBlank() -> road
                                else -> ""
                            }

                            val firstSegment = displayName.substringBefore(",").trim()

                            val placeTitle = extractPlaceTitle(
                                rawName = nameProp,
                                firstSegment = firstSegment,
                                fullAddress = displayName,
                                query = cleanQuery,
                                street = streetWithNumber,
                                city = city
                            )

                            val addressOnly = extractFormattedAddress(displayName, placeTitle, displayName)

                            val euclid = if (userLat != null && userLon != null) {
                                sqrt((lat - userLat).pow(2.0) + (lon - userLon).pow(2.0))
                            } else null

                            val distKm = if (userLat != null && userLon != null) {
                                haversineKm(userLat, userLon, lat, lon)
                            } else null

                            val osmAddrType = obj.optString("addresstype", obj.optString("type", "")).trim().lowercase(java.util.Locale.ROOT)
                            val isLocality = osmAddrType in setOf("city", "town", "village", "municipality", "administrative", "county", "state", "country")

                            list.add(
                                NominatimPlaceSuggestion(
                                    displayName = displayName,
                                    shortPlaceName = placeTitle,
                                    country = country,
                                    cityOrTown = city,
                                    latitude = lat,
                                    longitude = lon,
                                    euclideanDistance = euclid,
                                    distanceKm = distKm,
                                    formattedAddress = addressOnly,
                                    isLocalityOrCity = isLocality
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        // Ordenar por cercanía si tenemos GPS activo
        if (userLat != null && userLon != null) {
            list.sortedBy { it.euclideanDistance ?: Double.MAX_VALUE }
        } else {
            list
        }
    }

    private fun normalizeSearchText(raw: String): String {
        val decomposed = java.text.Normalizer.normalize(raw.trim(), java.text.Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase(java.util.Locale.ROOT)
    }

    /**
     * Ordena sugerencias priorizando coincidencias exactas de ciudad/lugar/POI sobre calles locales,
     * y desempatando por cercanía GPS dentro del mismo nivel de relevancia.
     */
    internal fun rankSuggestions(
        items: List<NominatimPlaceSuggestion>,
        query: String,
        userLat: Double?,
        userLon: Double?
    ): List<NominatimPlaceSuggestion> {
        val normQuery = normalizeSearchText(query)
        fun relevanceTier(item: NominatimPlaceSuggestion): Int {
            val normName = normalizeSearchText(item.shortPlaceName)
            val normCity = normalizeSearchText(item.cityOrTown)
            val isExactCity = item.isLocalityOrCity && (normName == normQuery || normCity == normQuery)
            val isExactName = normName == normQuery
            val isPrefixCity = item.isLocalityOrCity && (normName.startsWith(normQuery) || normCity.startsWith(normQuery))
            val isPrefixName = normName.startsWith(normQuery)
            return when {
                isExactCity -> 0
                isExactName -> 1
                isPrefixCity -> 2
                isPrefixName -> 3
                item.isLocalityOrCity -> 4
                else -> 5
            }
        }
        return items.sortedWith(
            compareBy<NominatimPlaceSuggestion> { relevanceTier(it) }
                .thenBy { if (userLat != null && userLon != null) (it.euclideanDistance ?: Double.MAX_VALUE) else 0.0 }
        )
    }

    internal fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2.0) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2.0)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return r * c
    }

    @SuppressLint("MissingPermission")
    suspend fun fetchCurrentDeviceLocation(context: Context): Pair<Double, Double>? {
        return try {
            val fusedClient = LocationServices.getFusedLocationProviderClient(context)
            val cts = CancellationTokenSource()
            val loc = suspendCancellableCoroutine { cont ->
                fusedClient.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                    .addOnSuccessListener { location ->
                        if (cont.isActive) cont.resume(location)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
                    .addOnCanceledListener {
                        if (cont.isActive) cont.resume(null)
                    }
            }
            if (loc != null) {
                loc.latitude to loc.longitude
            } else {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                val providers = lm?.getProviders(true).orEmpty()
                var best: android.location.Location? = null
                for (p in providers) {
                    val l = lm?.getLastKnownLocation(p) ?: continue
                    if (best == null || l.accuracy < best.accuracy) {
                        best = l
                    }
                }
                best?.let { it.latitude to it.longitude }
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Resuelve el nombre del lugar y el país para unas coordenadas GPS dadas (lat, lon).
     * Utiliza primero Geocoder del sistema y como respaldo la API pública de Nominatim.
     */
    @Suppress("DEPRECATION")
    suspend fun reverseGeocodeLocation(context: Context, lat: Double, lon: Double): Pair<String, String>? = withContext(Dispatchers.IO) {
        // 1. Intentar con Geocoder nativo de Android
        try {
            val geocoder = android.location.Geocoder(context, java.util.Locale.getDefault())
            val addresses = geocoder.getFromLocation(lat, lon, 1)
            if (!addresses.isNullOrEmpty()) {
                val addr = addresses[0]
                val feature = addr.featureName.orEmpty().trim()
                val locality = (addr.locality ?: addr.subAdminArea ?: addr.adminArea ?: "").trim()
                val country = addr.countryName.orEmpty().trim()
                val thoroughfare = addr.thoroughfare.orEmpty().trim()
                val firstSegment = addr.getAddressLine(0)?.substringBefore(",")?.trim().orEmpty()

                val place = extractPlaceTitle(
                    rawName = feature,
                    firstSegment = firstSegment,
                    fullAddress = addr.getAddressLine(0).orEmpty(),
                    query = "",
                    street = thoroughfare,
                    city = locality
                )
                if (place.isNotBlank()) {
                    return@withContext (place to country)
                }
            }
        } catch (_: Exception) {}

        // 2. Intentar con proveedor principal (Geoapify)
        val langTag = java.util.Locale.getDefault().language.ifBlank { "es" }
        val primaryReverse = runCatching {
            primaryProvider.reverseGeocode(lat, lon, langTag, context)
        }.getOrNull()
        if (primaryReverse != null && primaryReverse.first.isNotBlank()) {
            return@withContext primaryReverse
        }

        // 3. Respaldo mediante OpenStreetMap Nominatim Reverse
        fallbackProvider.reverseGeocode(lat, lon, langTag, context)
    }

    private suspend fun reverseWithNominatimInternal(
        lat: Double,
        lon: Double,
        language: String
    ): Pair<String, String>? = withContext(Dispatchers.IO) {
        try {
            val url = "https://nominatim.openstreetmap.org/reverse".toHttpUrlOrNull()
                ?.newBuilder()
                ?.addQueryParameter("lat", lat.toString())
                ?.addQueryParameter("lon", lon.toString())
                ?.addQueryParameter("format", "jsonv2")
                ?.addQueryParameter("addressdetails", "1")
                ?.addQueryParameter("accept-language", language.ifBlank { "es" })
                ?.build() ?: return@withContext null

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "TravelCashAndroidApp/1.0 (es; GestorGastosViajes)")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val bodyStr = response.body?.string() ?: return@withContext null
                val obj = org.json.JSONObject(bodyStr)
                val displayName = obj.optString("display_name", "").trim()
                val nameProp = obj.optString("name", "").trim()
                val addr = obj.optJSONObject("address")
                val country = addr?.optString("country", "")?.trim() ?: ""
                val city = (addr?.optString("city")
                    ?.takeIf { it.isNotBlank() }
                    ?: addr?.optString("town")?.takeIf { it.isNotBlank() }
                    ?: addr?.optString("village")?.takeIf { it.isNotBlank() }
                    ?: addr?.optString("municipality")?.takeIf { it.isNotBlank() }
                    ?: "").trim()
                val road = addr?.optString("road", "")?.trim() ?: ""

                val firstSegment = displayName.substringBefore(",").trim()
                val place = extractPlaceTitle(
                    rawName = nameProp,
                    firstSegment = firstSegment,
                    fullAddress = displayName,
                    query = "",
                    street = road,
                    city = city
                )
                return@withContext (place to country)
            }
        } catch (_: Exception) {
            null
        }
    }
}
