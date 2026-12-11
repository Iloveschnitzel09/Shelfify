package de.schnitzel.shelfify.funktionen

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.DialogInterface
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.Patterns
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.gson.Gson
import de.schnitzel.shelfify.R
import de.schnitzel.shelfify.api.ApiClient
import de.schnitzel.shelfify.api.ApiConfig.BASE_URL
import de.schnitzel.shelfify.api.AuthenticationRefreshListener
import de.schnitzel.shelfify.api.ConnectionGuard
import de.schnitzel.shelfify.api.AccountDeletionResult
import de.schnitzel.shelfify.prefs
import de.schnitzel.shelfify.util.adapter.MemberAdapter
import de.schnitzel.shelfify.util.disableButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request

private data class GroupMembersResponse(
    val owner: Boolean,
    val members: List<String>
)

class SettingsActivity : AppCompatActivity(), AuthenticationRefreshListener {
    private lateinit var editTextEmail: EditText
    private lateinit var editTextVerificationCode: EditText
    private lateinit var tvVerificationStatus: TextView
    private lateinit var verificationContainer: LinearLayout

    @SuppressLint("UseSwitchCompatOrMaterialCode") // shitty IDE won't shut up
    private lateinit var switchNotifications: Switch
    private lateinit var btnVerify: Button
    private lateinit var btnRequestCode: Button
    private lateinit var btnInvite: Button
    private lateinit var etJoinCode: EditText
    private lateinit var btnJoin: Button
    private lateinit var btnBlock: Button
    private lateinit var btnLeave: Button
    private lateinit var etInviteEmail: EditText
    private lateinit var btnDeleteData: Button

    private val client = ApiClient.client

    private var notificationWriteInProgress = false
    private var pendingNotify: Boolean? = null
    private var memberRequestId = 0
    private var memberGroupGeneration = 0
    private var observedAccountProvisionCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        observedAccountProvisionCount = ConnectionGuard.accountProvisionCount


        editTextEmail = findViewById(R.id.etEmail)
        editTextVerificationCode = findViewById(R.id.etVerificationCode)
        tvVerificationStatus = findViewById(R.id.tvVerificationStatus)
        verificationContainer = findViewById(R.id.verificationContainer)
        switchNotifications = findViewById(R.id.switchNotifications)
        btnRequestCode = findViewById(R.id.btnRequestCode)
        btnVerify = findViewById(R.id.btnVerify)
        btnInvite = findViewById(R.id.btnInvite)
        etInviteEmail = findViewById(R.id.etInviteEmail)
        etJoinCode = findViewById(R.id.etJoinCode)
        btnJoin = findViewById(R.id.btnJoin)
        btnLeave = findViewById(R.id.btnLeave)
        btnBlock = findViewById(R.id.btnBlock)
        btnDeleteData = findViewById(R.id.btnDelete)

        val emailHeader: MaterialCardView = findViewById(R.id.tvEmailHeader)
        val emailSection: LinearLayout = findViewById(R.id.emailSection)
        val notifyHeader: MaterialCardView = findViewById(R.id.tvNotificationsHeader)
        val notifySection: LinearLayout = findViewById(R.id.notificationsSection)
        val groupHeader: MaterialCardView = findViewById(R.id.tvGroupHeader)
        val groupSection: LinearLayout = findViewById(R.id.groupSection)
        val deleteHeader: MaterialCardView = findViewById(R.id.tvDeleteHeader)
        val deleteSection: LinearLayout = findViewById(R.id.deleteSection)

        loadCurrentSettings()

        emailHeader.setOnClickListener { emailSection.isVisible = !emailSection.isVisible }
        notifyHeader.setOnClickListener {
            if (prefs.getBoolean("verify", false)) {
                notifySection.isVisible = !notifySection.isVisible
            } else {
                toast("E-Mail muss erst verifiziert werden")
            }
        }
        groupHeader.setOnClickListener {
            if (!prefs.getString("email", "null").equals("null")) {
                groupSection.isVisible = !groupSection.isVisible
            } else {
                toast("E-Mail muss erst hinzugefügt werden")
            }
        }
        deleteHeader.setOnClickListener {
            deleteSection.isVisible = !deleteSection.isVisible
        }

        btnRequestCode.setOnClickListener {
            val email = editTextEmail.text.toString().trim()
            if (isValidEmail(email)) {
                requestVerificationCode(email)
            } else {
                toast("Bitte gültige E-Mail-Adresse eingeben")
            }
        }

        btnVerify.setOnClickListener {
            val code = editTextVerificationCode.text.toString().trim()
            if (code.length == 6) {
                verifyCode(code)
            } else {
                toast("Bitte gültigen 6-stelligen Code eingeben")
            }
        }

        switchNotifications.setOnClickListener { _ ->
            if (prefs.getBoolean("verify", false)) {
                setNotificationPreference(switchNotifications.isChecked)
                prefs.edit { putBoolean("verify", true) }
            } else {
                switchNotifications.isChecked = false
                setNotificationPreference(false)
                prefs.edit { putBoolean("verify", false) }
                toast("E-Mail muss erst verifiziert werden")
            }
        }

        btnInvite.setOnClickListener {
            disableButton(btnInvite, " Warte ", " Einladen ", 30)

            val email = etInviteEmail.text.toString().trim()
            if (!isValidEmail(email)) {
                toast("Bitte gültige E-Mail-Adresse eingeben")
                return@setOnClickListener
            }

            inviteGroup(email)
            etInviteEmail.text.clear()
        }

        btnJoin.setOnClickListener {
            val code = getCode() ?: return@setOnClickListener
            joinGroup(code)
            etJoinCode.text.clear()
        }

        btnBlock.setOnClickListener {
            val code = getCode() ?: return@setOnClickListener
            blockGroup(code)
            etJoinCode.text.clear()
        }

        btnLeave.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Gruppe verlassen")
                .setMessage("Bist du sicher, dass du die Datengruppe verlassen möchtest?")
                .setPositiveButton("Ja") { _, _ ->
                    leaveGroup()
                }
                .setNegativeButton("Abbrechen", null)
                .show()
        }

        btnDeleteData.setOnClickListener {
            deleteConfirmation()
        }

        showMembers()
        findViewById<TextView>(R.id.textViewVersion).text = getAppVersionText()
    }

    override fun onResume() {
        super.onResume()
        refreshIfAccountWasProvisioned()
    }

    override fun onAuthenticationRefreshed() {
        if (ConnectionGuard.accountProvisionCount == observedAccountProvisionCount) {
            showMembers()
        } else {
            refreshIfAccountWasProvisioned()
        }
    }

    private fun refreshIfAccountWasProvisioned() {
        val provisionCount = ConnectionGuard.accountProvisionCount
        if (provisionCount == observedAccountProvisionCount) return

        observedAccountProvisionCount = provisionCount
        invalidateMemberRequests()
        loadCurrentSettings()
        showMembers()
    }

    private fun getCode(): String? {
        val code = etJoinCode.text.toString()
        if (code.length != 6) {
            toast("Bitte gültigen Einladungscode eingeben")
            return null
        }
        return code
    }

    private fun loadCurrentSettings() {
        lifecycleScope.launch {
            val email = prefs.getString("email", "null") ?: "null"
            val pendingEmail = prefs.getString("pendingEmail", null) // NEU
            if (email != "null") {
                editTextEmail.setText(email)
            } else if (pendingEmail != null) {
                editTextEmail.setText(pendingEmail)
            } else {
                editTextEmail.text.clear()
            }

            val verified = prefs.getBoolean("verify", false)
            val notify = prefs.getBoolean("notify", false)

            if (verified) {
                switchNotifications.isEnabled = true
                btnVerify.isEnabled = false
                btnRequestCode.isEnabled = false
                editTextVerificationCode.isEnabled = false
            } else {
                switchNotifications.isEnabled = false
                btnVerify.isEnabled = true
                btnRequestCode.isEnabled = true
                editTextVerificationCode.isEnabled = true
            }

            switchNotifications.isChecked = notify
            updateVerificationUi(verified)
        }
    }

    private fun updateVerificationUi(verified: Boolean) {
        if (verified) {
            tvVerificationStatus.text = getString(R.string.status_verifiziert)
            tvVerificationStatus.setTextColor("#81C784".toColorInt())
        } else {
            tvVerificationStatus.text = getString(R.string.status_nicht_verifiziert)
            tvVerificationStatus.setTextColor("#FFB74D".toColorInt())
        }
        verificationContainer.isVisible = !verified && prefs.getBoolean("codeRequested", false)
    }

    private fun requestVerificationCode(email: String) {
        val accessToken = prefs.getString("accessToken", "")
        val requestedAccountId = prefs.getInt("app_id", -1)
        val body = FormBody.Builder()
            .add("email", email)
            .build()
        val request = Request.Builder()
            .url("$BASE_URL/requestVerification")
            .addHeader("Authorization", "Bearer $accessToken")
            .post(body)
            .build()

        lifecycleScope.launch {
            try {
                val responseCode = withContext(Dispatchers.IO) {
                    client.newCall(request).execute().use { response -> response.code }
                }

                when (responseCode) {
                    200 -> {
                        if (requestedAccountId == -1 ||
                            prefs.getInt("app_id", -1) != requestedAccountId
                        ) return@launch

                        toast("Verifizierungscode wurde gesendet")
                        prefs.edit {
                            putString("pendingEmail", email)
                            putBoolean("codeRequested", true)
                        }
                        updateVerificationUi(prefs.getBoolean("verify", false))
                        disableButton(
                            btnRequestCode,
                            "Erneut senden in ",
                            "Code erneut anfordern",
                            60
                        )
                    }

                    401 -> toast("Ungültige Anmeldedaten")
                    409 -> toast("Diese E-Mail-Adresse ist bereits vergeben")
                    429 -> toast("Bitte warte kurz, bevor du einen neuen Code anforderst")
                    502 -> toast("Netzwerkfehler")
                    else -> toast("Fehler beim Senden des Codes (Code: $responseCode)")
                }
            } catch (e: Exception) {
                Log.e("SettingsActivity", "Fehler beim Anfordern des Codes", e)
                toast("Netzwerkfehler")
            }
        }
    }

    private fun verifyCode(code: String) {
        val accessToken = prefs.getString("accessToken", "")
        val pendingEmail = prefs.getString("pendingEmail", null)?.takeIf { it.isNotBlank() }
        val body = FormBody.Builder()
            .add("code", code)
            .build()
        val request = Request.Builder()
            .url("$BASE_URL/verifyEmail")
            .addHeader("Authorization", "Bearer $accessToken")
            .post(body)
            .build()

        lifecycleScope.launch {
            try {
                val responseCode = withContext(Dispatchers.IO) {
                    client.newCall(request).execute().use { response -> response.code }
                }

                when (responseCode) {
                    200 -> {
                        // Ohne gespeicherte Adresse nichts als verifiziert markieren
                        val verifiedEmail = pendingEmail ?: return@launch
                        toast("E-Mail erfolgreich verifiziert")
                        prefs.edit {
                            putString("email", verifiedEmail)
                            putBoolean("verify", true)
                            putBoolean("codeRequested", false)
                            remove("pendingEmail")
                        }
                        loadCurrentSettings()
                    }

                    400 -> toast("Ungültiger Code oder keine offene Verifizierung")
                    401 -> toast("Ungültige Anmeldedaten")
                    409 -> toast("Diese E-Mail-Adresse ist bereits vergeben")
                    410 -> {
                        toast("Der Code ist abgelaufen, bitte fordere einen neuen an")
                        prefs.edit { putBoolean("codeRequested", false) }
                        updateVerificationUi(prefs.getBoolean("verify", false))
                    }

                    502 -> toast("Netzwerkfehler")
                    else -> toast("Fehler bei der Verifizierung (Code: $responseCode)")
                }
            } catch (e: Exception) {
                Log.e("SettingsActivity", "Fehler bei der Verifizierung", e)
                toast("Netzwerkfehler")
            }
        }
    }

    private fun setNotificationPreference(notify: Boolean) {
        val accessToken = prefs.getString("accessToken", "")
        val body = FormBody.Builder()
            .add("notify", notify.toString())
            .build()
        val request = Request.Builder()
            .url("$BASE_URL/updateNotify")
            .addHeader("Authorization", "Bearer $accessToken")
            .post(body)
            .build()

        pendingNotify = notify
        if (notificationWriteInProgress) return

        notificationWriteInProgress = true
        lifecycleScope.launch {
            while (pendingNotify != null) {
                val valueToWrite = pendingNotify ?: break
                pendingNotify = null

                val requestForValue = request.newBuilder()
                    .post(
                        FormBody.Builder()
                            .add("notify", valueToWrite.toString())
                            .build()
                    )
                    .build()

                val responseCode = try {
                    withContext(Dispatchers.IO) {
                        client.newCall(requestForValue).execute().use { response -> response.code }
                    }
                } catch (e: Exception) {
                    Log.e("SettingsActivity", "Fehler beim Speichern der Benachrichtigungseinstellung", e)
                    null
                }

                if (responseCode == 200) {
                    prefs.edit { putBoolean("notify", valueToWrite) }
                    if (pendingNotify == valueToWrite) {
                        pendingNotify = null
                    }
                    if (pendingNotify == null) {
                        toast("Benachrichtigungseinstellungen gespeichert")
                    }
                } else if (pendingNotify == null) {
                    toast(
                        when (responseCode) {
                            null, 502 -> "Netzwerkfehler"
                            401 -> "Ungültige Anmeldedaten"
                            else -> "Fehler beim Speichern der Einstellungen (Code: $responseCode)"
                        }
                    )
                    restoreNotificationSwitch()
                }
            }
            notificationWriteInProgress = false
        }
    }

    /** Zeigt wieder den zuletzt gespeicherten Wert an. */
    private fun restoreNotificationSwitch() {
        switchNotifications.isChecked = prefs.getBoolean("notify", false)
    }

    private fun inviteGroup(email: String) {
        val accessToken = prefs.getString("accessToken", "")
        val body = FormBody.Builder()
            .add("email", email)
            .build()
        val request = Request.Builder()
            .url("$BASE_URL/inviteUser")
            .addHeader("Authorization", "Bearer $accessToken")
            .post(body)
            .build()

        lifecycleScope.launch {
            try {
                val responseCode = withContext(Dispatchers.IO) {
                    client.newCall(request).execute().use { response -> response.code }
                }

                when (responseCode) {
                    200 -> toast("Einladung erfolgreich!")

                    401 -> toast("Token ungültig!")

                    403 -> toast("Blockierter Benutzer!")

                    404 -> toast("Kein Nutzer mit der Email vorhanden")

                    409 -> toast("Zu viele offene Einladungen, bitte warte kurz")

                    429 -> toast("Wurde schon eingeladen, bitte warte kurz")

                    else -> toast("Fehler: $responseCode")
                }

            } catch (e: Exception) {
                Log.e("SettingsActivity", e.stackTrace.contentToString())
                toast("Netzwerkfehler")
            }
        }
    }

    fun joinGroup(invCode: String) {
        val accessToken = prefs.getString("accessToken", "")
        val body = FormBody.Builder()
            .add("code", invCode)
            .build()
        val request = Request.Builder()
            .url("$BASE_URL/acceptInvitation")
            .addHeader("Authorization", "Bearer $accessToken")
            .post(body)
            .build()

        lifecycleScope.launch {
            try {
                val responseCode = withContext(Dispatchers.IO) {
                    client.newCall(request).execute().use { response -> response.code }
                }

                when (responseCode) {
                    200 -> {
                        toast("Beitritt erfolgreich!")
                        refreshMembersAfterGroupChange()
                    }

                    401 -> toast("Token ungültig!")

                    403 -> toast("Sie sind nicht der Empfänger dieser Einladung.")

                    400, 404 -> toast("Einladungscode ungültig!")

                    410 -> toast("Der Einladungscode ist abgelaufen!")

                    else -> toast("Fehler: $responseCode")
                }

            } catch (e: Exception) {
                Log.e("SettingsActivity", e.stackTrace.contentToString())
                toast("Netzwerkfehler")
            }
        }
    }

    fun blockGroup(invCode: String) {
        val accessToken = prefs.getString("accessToken", "")
        val body = FormBody.Builder()
            .add("code", invCode)
            .build()
        val request = Request.Builder()
            .url("$BASE_URL/blockInvitation")
            .addHeader("Authorization", "Bearer $accessToken")
            .post(body)
            .build()

        lifecycleScope.launch {
            try {
                val responseCode = withContext(Dispatchers.IO) {
                    client.newCall(request).execute().use { response -> response.code }
                }

                when (responseCode) {
                    200 -> toast("Einladung blockiert!")

                    401 -> toast("Token ungültig!")

                    400, 403, 404 -> toast("Einladungscode ungültig!")

                    else -> toast("Fehler: $responseCode")
                }

            } catch (e: Exception) {
                Log.e("SettingsActivity", e.stackTrace.contentToString())
                toast("Netzwerkfehler")
            }
        }
    }

    private fun leaveGroup() {
        val accessToken = prefs.getString("accessToken", "")
        val body = FormBody.Builder().build()
        val request = Request.Builder()
            .url("$BASE_URL/leaveGroup")
            .addHeader("Authorization", "Bearer $accessToken")
            .post(body)
            .build()

        lifecycleScope.launch {
            try {
                val responseCode = withContext(Dispatchers.IO) {
                    client.newCall(request).execute().use { response -> response.code }
                }

                when (responseCode) {
                    200 -> {
                        toast("Verlassen erfolgreich!")
                        // Danach gilt wieder die eigene Gruppe: Mitglieder neu laden
                        refreshMembersAfterGroupChange()
                    }

                    400 -> toast("Ungültige Anfrage!")

                    401 -> toast("Token ungültig!")

                    else -> toast("Fehler: $responseCode")
                }
            } catch (e: Exception) {
                Log.e("SettingsActivity", e.stackTrace.contentToString())
                toast("Netzwerkfehler")
            }
        }
    }

    private fun showMembers() {
        val currentRequest = ++memberRequestId
        val accessToken = prefs.getString("accessToken", "")
        val request = Request.Builder()
            .url("$BASE_URL/groupMembers")
            .addHeader("Authorization", "Bearer $accessToken")
            .post(FormBody.Builder().build())
            .build()

        lifecycleScope.launch {
            try {
                val (code, data) = withContext(Dispatchers.IO) {
                    client.newCall(request).execute().use { response ->
                        val parsed = if (response.isSuccessful) {
                            Gson().fromJson(
                                response.body?.string(),
                                GroupMembersResponse::class.java
                            )
                        } else null
                        response.code to parsed
                    }
                }

                if (currentRequest != memberRequestId) return@launch

                when {
                    data != null -> {
                        val rvMembers = findViewById<RecyclerView>(R.id.rvMembers)
                        val groupGeneration = memberGroupGeneration
                        rvMembers.layoutManager = LinearLayoutManager(this@SettingsActivity)
                        rvMembers.adapter = MemberAdapter(data.members.toMutableList(), data.owner) { email ->
                            onMemberKicked(email, groupGeneration)
                        }
                    }

                    code == 401 -> toast("Ungültige Anmeldedaten")
                    code == 502 -> toast("Netzwerkfehler")
                    else -> toast("Fehler beim Laden der Mitglieder (Code: $code)")
                }
            } catch (e: Exception) {
                Log.e("SettingsActivity", "Fehler beim Laden der Mitglieder", e)
                if (currentRequest == memberRequestId) {
                    toast("Netzwerkfehler")
                }
            }
        }
    }

    private fun refreshMembersAfterGroupChange() {
        invalidateMemberRequests()
        findViewById<RecyclerView>(R.id.rvMembers).adapter = null
        showMembers()
    }

    private fun invalidateMemberRequests() {
        memberRequestId++
        memberGroupGeneration++
    }

    private fun onMemberKicked(email: String, requestGroupGeneration: Int) {
        if (requestGroupGeneration != memberGroupGeneration) return

        (findViewById<RecyclerView>(R.id.rvMembers).adapter as? MemberAdapter)
            ?.removeMember(email)
        showMembers()
    }

    private fun deleteConfirmation() {
        val builder = AlertDialog.Builder(this)
        builder.setTitle("Daten löschen")
        builder.setMessage("Möchtest du deine Daten wirklich endgültig löschen?")
        var pos = false

        builder.setPositiveButton(

            "OK"
        ) { _, _ ->
            if (pos) {
                pos = false

                delete()
            } else {
                builder.setMessage("Wirklich sicher?")
                builder.show()
                pos = true
            }

        }

        builder.setNegativeButton(
            "Abbrechen"
        ) { dialog: DialogInterface?, _ ->
            dialog!!.cancel()
        }

        builder.show()
    }

    private fun delete() {
        val deletion = ConnectionGuard.deleteAccount()
        lifecycleScope.launch {
            when (val result = deletion.await()) {
                AccountDeletionResult.Success -> {
                    toast("Daten gelöscht")
                    clearDisplayedAccountData()
                    refreshIfAccountWasProvisioned()
                }
                is AccountDeletionResult.Rejected -> {
                    toast(
                        when (result.responseCode) {
                            401 -> "Ungültige Anmeldedaten"
                            502 -> "Netzwerkfehler"
                            else -> "Fehler beim Entfernen (Code: ${result.responseCode})"
                        }
                    )
                }
                AccountDeletionResult.Unreachable -> toast("Netzwerkfehler")
            }
        }
    }

    /** Entfernt alle Kontodaten der gelöschten Daten aus der Anzeige. */
    private fun clearDisplayedAccountData() {
        invalidateMemberRequests()
        findViewById<RecyclerView>(R.id.rvMembers).adapter = null
        editTextEmail.text.clear()
        editTextVerificationCode.text.clear()

        // liest die geleerten Prefs: Status "Nicht verifiziert", Switch aus und deaktiviert
        loadCurrentSettings()
    }

    private fun getAppVersionText(): String {
        val info: PackageInfo = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            packageManager.getPackageInfo(packageName, 0)
        }
        val versionCode = PackageInfoCompat.getLongVersionCode(info)
        return "Version ${info.versionName} (Build $versionCode)"
    }

    private fun isValidEmail(email: String): Boolean {
        return Patterns.EMAIL_ADDRESS.matcher(email).matches()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}