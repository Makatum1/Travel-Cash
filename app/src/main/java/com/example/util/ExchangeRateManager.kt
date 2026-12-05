package com.example.util

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.Locale

data class ExchangeRateSnapshot(
    val ratesToEur: Map<String, Double>,
    val rateDate: String,
    val isLive: Boolean
)

/**
 * Gestor de tipos de cambio con persistencia local (disponible sin conexión),
 * actualización online con fecha (Frankfurter / BCE) y sin asumir jamás 1.0 si falta un tipo.
 */
object ExchangeRateManager {
    private const val PREFS_NAME = "travel_cash_exchange_rates"
    private const val KEY_RATES_JSON = "rates_to_eur_json"
    private const val KEY_RATE_DATE = "rate_date"
    private const val KEY_IS_LIVE = "is_live"
    private const val KEY_LAST_FETCH_MS = "last_fetch_ms"
    private const val BUILTIN_SNAPSHOT_DATE = "2026-12-05"
    private const val REFRESH_INTERVAL_MS = 12L * 60L * 60L * 1000L // 12 horas

    private val builtinRatesToEur: Map<String, Double> by lazy {
        CurrencyCatalog.currencies.associate { it.code.uppercase(Locale.ROOT) to it.rateToEur }
    }

    private val _snapshot = MutableStateFlow(
        ExchangeRateSnapshot(
            ratesToEur = builtinRatesToEur,
            rateDate = BUILTIN_SNAPSHOT_DATE,
            isLive = false
        )
    )
    val snapshot: StateFlow<ExchangeRateSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedJson = prefs.getString(KEY_RATES_JSON, null)
            val savedDate = prefs.getString(KEY_RATE_DATE, null)?.takeIf { it.isNotBlank() } ?: BUILTIN_SNAPSHOT_DATE
            val isLive = prefs.getBoolean(KEY_IS_LIVE, false)
            val merged = builtinRatesToEur.toMutableMap()
            if (!savedJson.isNullOrBlank()) {
                runCatching {
                    val obj = JSONObject(savedJson)
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val code = keys.next().uppercase(Locale.ROOT)
                        val value = obj.optDouble(code, Double.NaN)
                        if (!value.isNaN() && value > 0.0) {
                            merged[code] = value
                        }
                    }
                }
            }
            merged["EUR"] = 1.0
            _snapshot.value = ExchangeRateSnapshot(
                ratesToEur = merged,
                rateDate = savedDate,
                isLive = isLive
            )
            initialized = true
        }
    }

    suspend fun refreshRatesIfNeeded(context: Context, force: Boolean = false): Boolean {
        init(context)
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastFetchMs = prefs.getLong(KEY_LAST_FETCH_MS, 0L)
        val now = System.currentTimeMillis()
        if (!force && lastFetchMs > 0L && (now - lastFetchMs) < REFRESH_INTERVAL_MS) {
            return false
        }

        return withContext(Dispatchers.IO) {
            runCatching {
                val url = URL("https://api.frankfurter.app/latest?from=EUR")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Accept", "application/json")
                }
                try {
                    if (conn.responseCode !in 200..299) return@withContext false
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val json = JSONObject(body)
                    val apiDate = json.optString("date", "").takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
                        ?: LocalDate.now().toString()
                    val ratesObj = json.optJSONObject("rates") ?: return@withContext false

                    val updated = builtinRatesToEur.toMutableMap()
                    updated["EUR"] = 1.0
                    val keys = ratesObj.keys()
                    while (keys.hasNext()) {
                        val code = keys.next().uppercase(Locale.ROOT)
                        val perEur = ratesObj.optDouble(code, Double.NaN)
                        if (!perEur.isNaN() && perEur > 0.0) {
                            // La API devuelve cuántas unidades de [code] equivalen a 1 EUR;
                            // rateToEur = cuántas EUR vale 1 unidad de [code].
                            updated[code] = 1.0 / perEur
                        }
                    }

                    val serialized = JSONObject().apply {
                        updated.forEach { (k, v) -> put(k, v) }
                    }.toString()

                    prefs.edit()
                        .putString(KEY_RATES_JSON, serialized)
                        .putString(KEY_RATE_DATE, apiDate)
                        .putBoolean(KEY_IS_LIVE, true)
                        .putLong(KEY_LAST_FETCH_MS, System.currentTimeMillis())
                        .apply()

                    _snapshot.value = ExchangeRateSnapshot(
                        ratesToEur = updated,
                        rateDate = apiDate,
                        isLive = true
                    )
                    true
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(false)
        }
    }

    /**
     * Devuelve el tipo de cambio tal que: amountInBaseCurrency = amount * rate.
     * Devuelve null si falta el tipo de alguna de las dos monedas (nunca asume 1.0).
     */
    fun getExchangeRateOrNull(fromCurrency: String, toBaseCurrency: String): Double? {
        val cleanFrom = fromCurrency.trim().uppercase(Locale.ROOT)
        val cleanTo = toBaseCurrency.trim().uppercase(Locale.ROOT)
        if (cleanFrom.isEmpty() || cleanTo.isEmpty()) return null
        if (cleanFrom == cleanTo) return 1.0

        val currentRates = _snapshot.value.ratesToEur
        val fromRate = currentRates[cleanFrom] ?: builtinRatesToEur[cleanFrom] ?: return null
        val toRate = currentRates[cleanTo] ?: builtinRatesToEur[cleanTo] ?: return null
        if (fromRate <= 0.0 || toRate <= 0.0) return null
        return fromRate / toRate
    }
}
