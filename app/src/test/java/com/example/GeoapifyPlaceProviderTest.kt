package com.example

import com.example.data.remote.GeoapifyPlaceProvider
import com.example.data.remote.NominatimPlaceSuggestion
import com.example.data.remote.NominatimService
import com.example.data.remote.PlaceSearchProvider
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GeoapifyPlaceProviderTest {

    @Test
    fun `parseGeoapifyResults extracts clean place title, address, and distance`() {
        val provider = GeoapifyPlaceProvider(
            apiKeyProvider = { "dummy-test-key" },
            client = OkHttpClient()
        )
        val sampleJson = """
            {
              "results": [
                {
                  "name": "Museo del Prado",
                  "formatted": "Museo del Prado, Calle de Ruiz de Alarcón, 23, 28014 Madrid, España",
                  "address_line1": "Museo del Prado",
                  "address_line2": "Calle de Ruiz de Alarcón, 23, 28014 Madrid, España",
                  "street": "Calle de Ruiz de Alarcón",
                  "housenumber": "23",
                  "city": "Madrid",
                  "country": "España",
                  "lat": 40.4137818,
                  "lon": -3.6921271
                }
              ]
            }
        """.trimIndent()

        val parsed = provider.parseGeoapifyResults(
            jsonBody = sampleJson,
            cleanQuery = "prado",
            userLat = 40.4168,
            userLon = -3.7038
        )

        assertEquals(1, parsed.size)
        val item = parsed.first()
        assertEquals("Museo del Prado", item.shortPlaceName)
        assertTrue(item.formattedAddress.contains("Calle de Ruiz de Alarcón"))
        assertEquals("Madrid", item.cityOrTown)
        assertEquals("España", item.country)
        assertNotNull(item.distanceKm)
    }

    @Test
    fun `NominatimService falls back when primary returns empty and caches results`() = runBlocking {
        val originalPrimary = NominatimService.primaryProvider
        val originalFallback = NominatimService.fallbackProvider
        NominatimService.clearSearchCache()

        var primaryCalls = 0
        var fallbackCalls = 0
        try {
            NominatimService.primaryProvider = object : PlaceSearchProvider {
                override val providerName: String = "TestPrimary"
                override suspend fun searchPlaces(
                    query: String,
                    userLat: Double?,
                    userLon: Double?,
                    limit: Int,
                    language: String,
                    context: android.content.Context?
                ): List<NominatimPlaceSuggestion> {
                    primaryCalls++
                    return emptyList()
                }

                override suspend fun reverseGeocode(
                    lat: Double,
                    lon: Double,
                    language: String,
                    context: android.content.Context?
                ): Pair<String, String>? = null
            }
            NominatimService.fallbackProvider = object : PlaceSearchProvider {
                override val providerName: String = "TestFallback"
                override suspend fun searchPlaces(
                    query: String,
                    userLat: Double?,
                    userLon: Double?,
                    limit: Int,
                    language: String,
                    context: android.content.Context?
                ): List<NominatimPlaceSuggestion> {
                    fallbackCalls++
                    return listOf(
                        NominatimPlaceSuggestion(
                            displayName = "Retiro, Madrid, España",
                            shortPlaceName = "Retiro",
                            country = "España",
                            cityOrTown = "Madrid",
                            latitude = 40.4153,
                            longitude = -3.6845,
                            euclideanDistance = 0.01,
                            distanceKm = 1.1,
                            formattedAddress = "Madrid, España"
                        )
                    )
                }

                override suspend fun reverseGeocode(
                    lat: Double,
                    lon: Double,
                    language: String,
                    context: android.content.Context?
                ): Pair<String, String>? = null
            }

            val first = NominatimService.searchPlacesByProximity("retiro", 40.41, -3.70)
            val second = NominatimService.searchPlacesByProximity("retiro", 40.41, -3.70)

            assertEquals(1, first.size)
            assertEquals("Retiro", second.first().shortPlaceName)
            assertEquals(1, primaryCalls)
            assertEquals(1, fallbackCalls) // Segunda llamada salió de caché
        } finally {
            NominatimService.primaryProvider = originalPrimary
            NominatimService.fallbackProvider = originalFallback
            NominatimService.clearSearchCache()
        }
    }

    @Test
    fun `city match ranks above nearby street with same name`() {
        val provider = GeoapifyPlaceProvider(
            apiKeyProvider = { "dummy-test-key" },
            client = OkHttpClient()
        )
        val sampleJson = """
            {
              "results": [
                {
                  "name": "Calle de Ponferrada",
                  "result_type": "street",
                  "formatted": "Calle de Ponferrada, 28029 Madrid, España",
                  "address_line1": "Calle de Ponferrada",
                  "address_line2": "28029 Madrid, España",
                  "street": "Calle de Ponferrada",
                  "city": "Madrid",
                  "country": "España",
                  "lat": 40.4780,
                  "lon": -3.7110
                },
                {
                  "name": "Ponferrada",
                  "result_type": "city",
                  "formatted": "Ponferrada, León, Castilla y León, España",
                  "address_line1": "Ponferrada",
                  "address_line2": "León, Castilla y León, España",
                  "city": "Ponferrada",
                  "country": "España",
                  "lat": 42.5466,
                  "lon": -6.5962
                }
              ]
            }
        """.trimIndent()

        val parsed = provider.parseGeoapifyResults(
            jsonBody = sampleJson,
            cleanQuery = "ponferrada",
            userLat = 40.4750,
            userLon = -3.7100
        )
        val ranked = NominatimService.rankSuggestions(parsed, "ponferrada", 40.4750, -3.7100)

        assertEquals(2, ranked.size)
        assertEquals("Ponferrada", ranked[0].shortPlaceName)
        assertTrue(ranked[0].isLocalityOrCity)
        assertTrue(ranked[1].displayName.contains("Calle de Ponferrada"))
        assertTrue(!ranked[1].isLocalityOrCity)
    }
}
