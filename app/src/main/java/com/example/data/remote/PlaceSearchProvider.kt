package com.example.data.remote

import android.content.Context
import kotlinx.coroutines.Dispatchers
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
            val urlBuilder = "$baseUrl/autocomplete".toHttpUrlOrNull()
                ?.newBuilder()
                ?.addQueryParameter("text", cleanQuery)
                ?.addQueryParameter("lang", language.ifBlank { "es" })
                ?.addQueryParameter("limit", limit.coerceIn(1, 20).toString())
                ?.addQueryParameter("format", "json")
                ?.addQueryParameter("apiKey", apiKey)
                ?: return@withContext emptyList()

            if (userLat != null && userLon != null) {
                urlBuilder.addQueryParameter("bias", String.format(Locale.US, "proximity:%.6f,%.6f", userLon, userLat))
            }

            val request = Request.Builder()
                .url(urlBuilder.build())
                .header("Accept", "application/json")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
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

            val fullAddress = formatted.ifBlank {
                listOf(line1, obj.optString("address_line2", "").trim())
                    .filter { it.isNotBlank() }
                    .joinToString(", ")
            }
            val firstSegment = line1.ifBlank { fullAddress.substringBefore(",").trim() }

            val placeTitle = NominatimService.extractPlaceTitle(
                rawName = rawName,
                firstSegment = firstSegment,
                fullAddress = fullAddress,
                query = cleanQuery,
                street = streetWithNumber,
                city = city
            )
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
                    formattedAddress = addressOnly
                )
            )
        }
        return list
    }
}
