package de.schnitzel.shelfify.funktionen

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.schnitzel.shelfify.api.ApiClient
import de.schnitzel.shelfify.api.ApiConfig.BASE_URL
import de.schnitzel.shelfify.prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request

class AddProductViewModel : ViewModel() {

    sealed class State {
        object Idle : State()
        object Submitting : State()
        object Succeeded : State()
        data class Failed(val message: String) : State()
    }

    private val client = ApiClient.client
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    fun addNewProduct(ean: String, name: String, datum: String, addEan: Boolean, quantity: String) {
        if (_state.value == State.Submitting) return

        _state.value = State.Submitting
        viewModelScope.launch {
            _state.value = try {
                submitProduct(ean, name, datum, addEan, quantity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("AddProduct", "Fehler beim Hinzufügen des Produkts", e)
                State.Failed("Fehler beim Hinzufügen")
            }
        }
    }

    fun acknowledgeResult() {
        if (_state.value != State.Submitting) {
            _state.value = State.Idle
        }
    }

    private suspend fun submitProduct(
        ean: String,
        name: String,
        datum: String,
        addEan: Boolean,
        quantity: String
    ): State {
        val accessToken = prefs.getString("accessToken", "")
        if (addEan) {

            val eanFormBody = FormBody.Builder()
                .add("ean", ean)
                .add("productName", name)
                .build()

            val eanRequest = Request.Builder()
                .url("$BASE_URL/addEan")
                .addHeader("Authorization", "Bearer $accessToken")
                .post(eanFormBody)
                .build()

            val eanCode = withContext(Dispatchers.IO) {
                client.newCall(eanRequest).execute().use { response ->
                    if (response.isSuccessful) null else response.code
                }
            }

            if (eanCode != null) {
                val message = when (eanCode) {
                    400 -> "Fehler beim EAN-Hinzufügen"
                    409 -> "Name schon vorhanden"
                    502 -> "Netzwerkfehler"
                    else -> {
                        Log.e("AddProduct", "Unerwarteter /addEan-Fehler, Code: $eanCode")
                        "Unerwarteter EAN Fehler: $eanCode"
                    }
                }
                return State.Failed(message)
            }
        }

        val addProductBody = FormBody.Builder()
            .add("ean", ean)
            .add("ablaufdatum", datum)
            .add("quantity", quantity)
            .build()

        val addProductRequest = Request.Builder()
            .url("$BASE_URL/addProduct")
            .addHeader("Authorization", "Bearer $accessToken")
            .post(addProductBody)
            .build()

        val responseCode = withContext(Dispatchers.IO) {
            client.newCall(addProductRequest).execute().use { response -> response.code }
        }

        return when (responseCode) {
            200 -> State.Succeeded
            409 -> State.Failed("Produktname oder EAN existiert bereits")
            else -> State.Failed("Fehler beim Hinzufügen (Code: $responseCode)")
        }
    }
}
