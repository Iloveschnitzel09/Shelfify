package de.schnitzel.shelfify.api

import android.content.SharedPreferences

import android.util.Log
import androidx.core.content.edit
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import de.schnitzel.shelfify.api.ApiConfig.BASE_URL
import de.schnitzel.shelfify.util.Products
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private val syncClient = OkHttpClient.Builder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .callTimeout(10, TimeUnit.SECONDS)
    .build()

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

/**
 * Ergebnis eines Syncs. Verbindungsfehler und abgelehnte Zugangsdaten müssen
 * unterschiedlich behandelt werden: Bei Verbindungsfehlern wird später erneut
 * versucht, bei abgelehnten Zugangsdaten hilft ein Retry nicht.
 */
enum class SyncResult {
    SUCCESS,

    /** Server nicht erreichbar oder unbrauchbare Antwort. */
    UNREACHABLE,

    /** Der Server hat das gespeicherte Refresh-Token abgelehnt. */
    CREDENTIALS_REJECTED
}

suspend fun syncWithServer(prefs: SharedPreferences): SyncResult = withContext(Dispatchers.IO) {
    try {
        val savedRefreshToken = prefs.getString("refreshToken", null)

        if (savedRefreshToken != null) {
            val body = """{"refreshToken":"$savedRefreshToken"}""".toRequestBody(JSON_MEDIA_TYPE)
            val request = Request.Builder()
                .url("$BASE_URL/refreshToken")
                .post(body)
                .build()

            syncClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    return@withContext parseAndSaveUserData(response.body?.string(), prefs)
                }

                Log.e("Sync", "Refresh fehlgeschlagen: Code ${response.code}")

                // Der Server war erreichbar und hat die Zugangsdaten abgelehnt:
                // kein Verbindungsproblem und kein stilles neues Konto
                return@withContext if (response.code == 401 || response.code == 403) {
                    SyncResult.CREDENTIALS_REJECTED
                } else {
                    SyncResult.UNREACHABLE
                }
            }
        }

        val legacyId = prefs.getInt("app_id", -1)
        val legacyToken = prefs.getString("token", null)
        if (legacyId != -1 && !legacyToken.isNullOrBlank() && legacyToken != "null") {
            return@withContext migrateLegacyUser(legacyId, legacyToken, prefs)
        }

        registerNewUser(prefs)
    } catch (e: Exception) {
        Log.e("Sync", "Server nicht erreichbar: ${e.message}")
        SyncResult.UNREACHABLE
    }
}

private fun migrateLegacyUser(
    legacyId: Int,
    legacyToken: String,
    prefs: SharedPreferences
): SyncResult {
    val url = "$BASE_URL/appSync".toHttpUrl().newBuilder()
        .addQueryParameter("id", legacyId.toString())
        .addQueryParameter("token", legacyToken)
        .build()
    val request = Request.Builder().url(url).get().build()

    return syncClient.newCall(request).execute().use { response ->
        if (response.isSuccessful) {
            return parseAndSaveUserData(response.body?.string(), prefs)
        }
        Log.e("Sync", "Legacy-appSync fehlgeschlagen: Code ${response.code}")
        if (response.code == 401 || response.code == 403) {
            SyncResult.CREDENTIALS_REJECTED
        } else {
            SyncResult.UNREACHABLE
        }
    }
}

private fun registerNewUser(prefs: SharedPreferences): SyncResult {
    val request = Request.Builder().url("$BASE_URL/appSync").get().build()

    return syncClient.newCall(request).execute().use { response ->
        if (response.isSuccessful) {
            parseAndSaveUserData(response.body?.string(), prefs)
        } else {
            Log.e("Sync", "appSync fehlgeschlagen: Code ${response.code}")
            SyncResult.UNREACHABLE
        }
    }
}

private fun parseAndSaveUserData(jsonStr: String?, prefs: SharedPreferences): SyncResult {
    if (jsonStr.isNullOrEmpty()) return SyncResult.UNREACHABLE

    return try {
        val json = JSONObject(jsonStr)

        prefs.edit {
            putString("accessToken", json.getString("accessToken"))
            putString("refreshToken", json.getString("refreshToken"))
            putInt("app_id", json.getInt("id"))

            // Optionale Felder mit Fallbacks
            putString("email", json.optString("email", "null"))
            putBoolean("notify", json.optBoolean("notify", false))
            putBoolean("verify", json.optBoolean("verified", false))
            remove("token")
        }
        SyncResult.SUCCESS
    } catch (e: JSONException) {
        // z. B. Proxy liefert 200 mit HTML statt JSON
        Log.e("Sync", "Unerwartete Server-Antwort: ${e.message}")
        SyncResult.UNREACHABLE
    }
}

// Gson umgeht die Null-Checks von Kotlin: ein fehlendes "name" im JSON ergibt hier null
private data class ProductDto(
    val name: String?,
    val menge: Int?,
    val ablaufdatum: String?
)

suspend fun productRequest(request: Request, client: OkHttpClient): List<Products>? =
    withContext(Dispatchers.IO) {
        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val jsonResponse = response.body?.string() ?: return@withContext null
                    val listType = object : TypeToken<List<ProductDto?>>() {}.type
                    val parsed: List<ProductDto?>? = Gson().fromJson(jsonResponse, listType)

                    return@withContext parsed?.mapNotNull { dto ->
                        val validName = dto?.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        Products(
                            name = validName,
                            menge = dto.menge ?: 0,
                            ablaufdatum = dto.ablaufdatum ?: ""
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("ProductRequest", "Fehler beim Laden: ${e.message}")
        }
        null
    }
