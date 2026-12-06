package com.example.data.remote

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Interfaz intercambiable para proveedores de búsqueda de ubicaciones y geocodificación inversa.
 * Permite cambiar fácilmente entre Geoapify, Nominatim u otro proveedor sin tocar la UI ni el ViewModel.
 */
interface PlaceSearchProvider {
    val providerName: String

    suspend fun searchPlaces(
        query: String,
        userLat: Double?,
        userLon: Double?,
        limit: Int = 15,
        language: String = "es",
        context: Context? = null
    ): List<NominatimPlaceSuggestion>

    suspend fun reverseGeocode(
        lat: Double,
        lon: Double,
        language: String = "es",
        context: Context? = null
    ): Pair<String, String>?
}

class GeoapifyPlaceProvider(
    private val apiKeyProvider: () -> String,
    private val client: OkHttpClient,
    private val baseUrl: String = "https://api.geoapify.com/v1/geocode"
) : PlaceSearchProvider {

    override val providerName: String = "Geoapify"

    override suspend fun searchPlaces(
        query: String,
        userLat: Double?,
        userLon: Double?,
        limit: Int,
        language: String,
        context: Context?
    ): List<NominatimPlaceSuggestion> = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider().trim()
        val cleanQuery = query.trim()
        if (apiKey.isEmpty() || cleanQuery.length < 2) return@withContext emptyList()

        try {
            val lang = language.ifBlank { "es" }
            val maxResults = limit.coerceIn(1, 20)

            // Consultar en paralelo:
            // 1) Autocomplete con sesgo por cercanía (ideal para calles, comercios y POIs cercanos)
            // 2) Search global sin sesgo de proximidad (ideal para ciudades, pueblos y destinos lejanos como "Ponferrada")
            val (globalResults, localResults) = coroutineScope {
                val globalDeferred = async {
                    val searchUrl = "$baseUrl/search".toHttpUrlOrNull()
                        ?.newBuilder()
                        ?.addQueryParameter("text", cleanQuery)
                        ?.addQueryParameter("lang", lang)
                        ?.addQueryParameter("limit", maxResults.coerceAtMost(10).toString())
                        ?.addQueryParameter("format", "json")
                        ?.addQueryParameter("apiKey", apiKey)
                        ?.build()
                    if (searchUrl != null) {
                        executeGeoapifyCall(searchUrl.toString(), cleanQuery, userLat, userLon)
                    } else emptyList()
                }
                val localDeferred = async {
                    val autoBuilder = "$baseUrl/autocomplete".toHttpUrlOrNull()
                        ?.newBuilder()
                        ?.addQueryParameter("text", cleanQuery)
                        ?.addQueryParameter("lang", lang)
                        ?.addQueryParameter("limit", maxResults.toString())
                        ?.addQueryParameter("format", "json")
                        ?.addQueryParameter("apiKey", apiKey)
                    if (autoBuilder != null) {
                        if (userLat != null && userLon != null) {
                            autoBuilder.addQueryParameter("bias", String.format(Locale.US, "proximity:%.6f,%.6f", userLon, userLat))
                        }
                        executeGeoapifyCall(autoBuilder.build().toString(), cleanQuery, userLat, userLon)
                    } else emptyList()
                }
                globalDeferred.await() to localDeferred.await()
            }

            val merged = mutableListOf<NominatimPlaceSuggestion>()
            val seenCoords = mutableSetOf<String>()
            for (item in (globalResults + localResults)) {
                val key = String.format(Locale.US, "%.3f,%.3f", item.latitude, item.longitude)
                if (seenCoords.add(key)) {
                    merged.add(item)
                }
            }
            merged
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun executeGeoapifyCall(
        url: String,
        cleanQuery: String,
        userLat: Double?,
        userLon: Double?
    ): List<NominatimPlaceSuggestion> {
        return try {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                val body = response.body?.string() ?: return emptyList()
                parseGeoapifyResults(body, cleanQuery, userLat, userLon)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun reverseGeocode(
        lat: Double,
        lon: Double,
        language: String,
        context: Context?
    ): Pair<String, String>? = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) return@withContext null

        try {
            val url = "$baseUrl/reverse".toHttpUrlOrNull()
                ?.newBuilder()
                ?.addQueryParameter("lat", lat.toString())
                ?.addQueryParameter("lon", lon.toString())
                ?.addQueryParameter("lang", language.ifBlank { "es" })
                ?.addQueryParameter("format", "json")
                ?.addQueryParameter("apiKey", apiKey)
                ?.build() ?: return@withContext null

            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string() ?: return@withContext null
                val results = parseGeoapifyResults(body, "", lat, lon)
                val first = results.firstOrNull() ?: return@withContext null
                first.shortPlaceName to first.country
            }
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseGeoapifyResults(
        jsonBody: String,
        cleanQuery: String,
        userLat: Double?,
        userLon: Double?
    ): List<NominatimPlaceSuggestion> {
        val root = JSONObject(jsonBody)
        val array = root.optJSONArray("results") ?: return emptyList()
        val list = mutableListOf<NominatimPlaceSuggestion>()
        val seenCoords = mutableSetOf<String>()

        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val lat = obj.optDouble("lat", Double.NaN)
            val lon = obj.optDouble("lon", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) continue

            val coordKey = String.format(Locale.US, "%.3f,%.3f", lat, lon)
            if (!seenCoords.add(coordKey)) continue

            val rawName = obj.optString("name", "").trim()
            val formatted = obj.optString("formatted", "").trim()
            val line1 = obj.optString("address_line1", "").trim()
            val street = obj.optString("street", "").trim()
            val houseNumber = obj.optString("housenumber", "").trim()
            val streetWithNumber = when {
                street.isNotBlank() && houseNumber.isNotBlank() -> "$street, $houseNumber"
                street.isNotBlank() -> street
                else -> ""
            }
            val city = (obj.optString("city").takeIf { it.isNotBlank() }
                ?: obj.optString("town").takeIf { it.isNotBlank() }
                ?: obj.optString("village").takeIf { it.isNotBlank() }
                ?: obj.optString("municipality").takeIf { it.isNotBlank() }
                ?: obj.optString("county").takeIf { it.isNotBlank() }
                ?: "").trim()
            val country = obj.optString("country", "").trim()
            val resultType = obj.optString("result_type", "").trim().lowercase(Locale.ROOT)
            val isLocality = resultType in setOf("city", "town", "village", "municipality", "county", "state", "country")

            val fullAddress = formatted.ifBlank {
                listOf(line1, obj.optString("address_line2", "").trim())
                    .filter { it.isNotBlank() }
                    .joinToString(", ")
            }
            val firstSegment = line1.ifBlank { fullAddress.substringBefore(",").trim() }

            val placeTitle = if (isLocality && city.isNotBlank() && rawName.isBlank()) {
                city
            } else if (isLocality && rawName.isNotBlank()) {
                rawName
            } else {
                NominatimService.extractPlaceTitle(
                    rawName = rawName,
                    firstSegment = firstSegment,
                    fullAddress = fullAddress,
                    query = cleanQuery,
                    street = streetWithNumber,
                    city = city
                )
            }
            val addressOnly = NominatimService.extractFormattedAddress(fullAddress, placeTitle, fullAddress)

            val euclid = if (userLat != null && userLon != null) {
                sqrt((lat - userLat).pow(2.0) + (lon - userLon).pow(2.0))
            } else null
            val distKm = if (userLat != null && userLon != null) {
                NominatimService.haversineKm(userLat, userLon, lat, lon)
            } else null

            list.add(
                NominatimPlaceSuggestion(
                    displayName = fullAddress,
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
        return list
    }
}
