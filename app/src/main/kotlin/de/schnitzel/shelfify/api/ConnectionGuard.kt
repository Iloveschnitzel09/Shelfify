package de.schnitzel.shelfify.api

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import de.schnitzel.shelfify.funktionen.sub.NoConnectionActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import androidx.core.content.edit
import kotlinx.coroutines.NonCancellable
import okhttp3.Request
import kotlin.time.Duration.Companion.milliseconds

sealed class AccountDeletionResult {
    object Success : AccountDeletionResult()
    data class Rejected(val responseCode: Int) : AccountDeletionResult()
    object Unreachable : AccountDeletionResult()
}

interface AuthenticationRefreshListener {
    fun onAuthenticationRefreshed()
}

/**
 * Prüft die Verbindung zum Shelfify-Server und sperrt die App über
 * den NoConnectionActivity-Screen, wenn der Server nicht erreichbar ist.
 * Entscheidend ist nur die Server-Antwort, nicht ob "Internet" da ist.
 *
 * Lehnt der Server die gespeicherten Zugangsdaten ab, ist das kein Verbindungsproblem:
 * Dann gibt es weder Sperrscreen noch Retries, sondern den Hinweis zur Wiederherstellung
 * (siehe [showRecoveryPrompt]). Ein neues Konto wird dabei nie stillschweigend angelegt.
 *
 * Auslöser für eine Prüfung:
 *  - fehlgeschlagene API-Requests (über ApiClient)
 *  - Verlust eines Netzwerks
 *  - Activity kommt in den Vordergrund (mit Drossel)
 *  - regelmäßig, solange eine Activity im Vordergrund ist
 */
object ConnectionGuard {

    // Regelmäßige Prüfung, solange eine Activity im Vordergrund ist
    private const val CHECK_INTERVAL_MS = 30 * 1000L

    // Beim Resume nicht öfter als alle 30 s prüfen (Activity-Wechsel sind häufig)
    private const val RESUME_THROTTLE_MS = 30 * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val syncMutex = Mutex()
    private lateinit var app: Application
    private var accountDeletionJob: Deferred<AccountDeletionResult>? = null

    private var resumedActivity: WeakReference<Activity>? = null
    private var lockActivity: WeakReference<NoConnectionActivity>? = null
    private var lockRequestedAt = 0L
    private var checking = false
    private var periodicJob: Job? = null
    private var lastSuccessfulSync = 0L

    // Zählt jedes Resume einer Activity, damit veraltete Prüfergebnisse erkannt werden
    private var resumeCount = 0

    private var credentialsRejected = false
    private var recoveryDialog: AlertDialog? = null
    private var recoveryDialogOwner: WeakReference<Activity>? = null

    /**
     * Zählt, wie oft die App nach einem Verbindungsverlust wieder verbunden wurde.
     * Activities vergleichen den Wert in onResume und laden ihre Daten neu, wenn er sich geändert hat.
     */
    @Volatile
    var reconnectCount = 0
        private set

    @Volatile
    var accountProvisionCount = 0
        private set

    fun init(application: Application) {
        app = application
        registerLifecycleCallbacks()
        registerNetworkCallback()
    }

    /**
     * Synchronisiert mit dem Server. Läuft immer nur einmal gleichzeitig,
     * damit nicht zwei parallele Syncs jeweils einen neuen Account anlegen.
     */
    suspend fun syncNow(): SyncResult = syncMutex.withLock {
        val prefs = app.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val previousAccessToken = prefs.getString("accessToken", null)
        val result = withContext(NonCancellable) { syncWithServer(prefs) }
        if (result == SyncResult.SUCCESS) {
            lastSuccessfulSync = SystemClock.elapsedRealtime()
            credentialsRejected = false
            val currentAccessToken = prefs.getString("accessToken", null)
            if (previousAccessToken.isNullOrBlank() && !currentAccessToken.isNullOrBlank()) {
                accountProvisionCount++
            }
            if (!currentAccessToken.isNullOrBlank() && currentAccessToken != previousAccessToken) {
                mainHandler.post {
                    val activity = resumedActivity?.get()
                    if (activity is AuthenticationRefreshListener &&
                        !activity.isFinishing &&
                        !activity.isDestroyed
                    ) {
                        activity.onAuthenticationRefreshed()
                    }
                }
            }
        }
        result
    }

    /** Clears account state without racing a sync response that could restore its credentials. */
    suspend fun clearAccountData() {
        syncMutex.withLock {
            app.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                .edit {
                    clear()
                }
        }

    }

    /** Deletes the account independently of any Activity lifecycle. */
    fun deleteAccount(): Deferred<AccountDeletionResult> {
        accountDeletionJob?.takeIf { it.isActive }?.let { return it }

        return scope.async {
            val result = try {
                syncMutex.withLock {
                    val accessToken = app.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                        .getString("accessToken", "")
                    val request = Request.Builder()
                        .url("${ApiConfig.BASE_URL}/deleteAcc")
                        .addHeader("Authorization", "Bearer $accessToken")
                        .delete()
                        .build()
                    val responseCode = withContext(Dispatchers.IO) {
                        ApiClient.client.newCall(request).execute().use { response -> response.code }
                    }

                    if (responseCode != 200) {
                        AccountDeletionResult.Rejected(responseCode)
                    } else {
                        app.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                            .edit { clear() }
                        AccountDeletionResult.Success
                    }
                }
            } catch (e: Exception) {
                Log.e("ConnectionGuard", "Fehler beim Löschen des Kontos", e)
                AccountDeletionResult.Unreachable
            }

            if (result == AccountDeletionResult.Success) {
                try {
                    syncNow()
                } catch (e: Exception) {
                    Log.e("ConnectionGuard", "Fehler beim erneuten Synchronisieren", e)
                }
            }
            result
        }.also { accountDeletionJob = it }
    }

    /** Wird vom Sperrscreen benutzt. Bei Erfolg laden die Activities ihre Daten neu. */
    suspend fun retryFromLock(): SyncResult {
        val result = syncNow()
        when (result) {
            SyncResult.SUCCESS -> reconnectCount++
            SyncResult.CREDENTIALS_REJECTED -> onCredentialsRejected()
            SyncResult.UNREACHABLE -> Unit
        }
        return result
    }

    /** Wird vom ApiClient bei jedem Verbindungsfehler aufgerufen (beliebiger Thread). */
    fun reportConnectionFailure() {
        mainHandler.post {
            if (resumedActivity?.get() != null) checkServer(respectThrottle = false)
        }
    }

    private fun registerLifecycleCallbacks() {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity is NoConnectionActivity) lockActivity = WeakReference(activity)
            }

            override fun onActivityDestroyed(activity: Activity) {
                if (activity is NoConnectionActivity && lockActivity?.get() === activity) {
                    lockActivity = null
                }
                if (recoveryDialogOwner?.get() === activity) {
                    recoveryDialog?.dismiss()
                    recoveryDialog = null
                    recoveryDialogOwner = null
                }
            }

            override fun onActivityResumed(activity: Activity) {
                resumedActivity = WeakReference(activity)
                resumeCount++
                if (activity is NoConnectionActivity) return

                // Abgelehnte Zugangsdaten: nicht weiter prüfen, nur den Hinweis zeigen
                if (credentialsRejected) {
                    showRecoveryPrompt(activity)
                    return
                }

                checkServer(respectThrottle = true)
                startPeriodicCheck()
            }

            override fun onActivityPaused(activity: Activity) {
                if (resumedActivity?.get() === activity) resumedActivity = null
                stopPeriodicCheck()
            }

            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        })
    }

    /**
     * Netzwerk-Events sind nur ein Auslöser für eine sofortige Server-Prüfung.
     * Ob gesperrt wird, entscheidet allein die Server-Antwort.
     */
    private fun registerNetworkCallback() {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                mainHandler.postDelayed({
                    if (resumedActivity?.get() != null) checkServer(respectThrottle = false)
                }, 1500)
            }
        })
    }

    private fun startPeriodicCheck() {
        periodicJob?.cancel()
        periodicJob = scope.launch {
            while (true) {
                delay(CHECK_INTERVAL_MS.milliseconds)
                checkServer(respectThrottle = false)
            }
        }
    }

    private fun stopPeriodicCheck() {
        periodicJob?.cancel()
        periodicJob = null
    }

    private fun checkServer(respectThrottle: Boolean) {
        // Solange der Sperrscreen offen ist, versucht er sich selbst erneut
        if (checking || credentialsRejected || isLockShowing()) return

        // Gedrosselt wird erst nach einem erfolgreichen Sync: Die erste Prüfung läuft immer
        if (respectThrottle &&
            lastSuccessfulSync != 0L &&
            SystemClock.elapsedRealtime() - lastSuccessfulSync < RESUME_THROTTLE_MS
        ) return

        checking = true
        val startedAtResume = resumeCount
        scope.launch {
            var superseded = false
            try {
                when (syncNow()) {
                    SyncResult.SUCCESS -> Unit
                    SyncResult.CREDENTIALS_REJECTED -> onCredentialsRejected()
                    SyncResult.UNREACHABLE -> {
                        // Ist seit dem Start der Prüfung eine Activity neu im Vordergrund,
                        // zählt das Ergebnis nicht: erst eine aktuelle Prüfung darf sperren
                        if (startedAtResume == resumeCount) {
                            showLock()
                        } else {
                            superseded = true
                        }
                    }
                }
            } finally {
                checking = false
            }

            if (superseded) checkServer(respectThrottle = false)
        }
    }

    /** true, wenn die Sperr-Activity wirklich existiert oder gerade gestartet wird. */
    private fun isLockShowing(): Boolean {
        val lock = lockActivity?.get()
        if (lock != null && !lock.isFinishing && !lock.isDestroyed) return true

        // Start wurde angefordert, die Activity ist aber noch nicht erstellt
        return SystemClock.elapsedRealtime() - lockRequestedAt < 2000
    }

    private fun showLock() {
        // Ist die App im Hintergrund, wird beim nächsten Resume neu geprüft
        val activity = resumedActivity?.get() ?: return
        if (activity is NoConnectionActivity || isLockShowing()) return

        lockRequestedAt = SystemClock.elapsedRealtime()
        activity.startActivity(Intent(activity, NoConnectionActivity::class.java))
    }

    private fun onCredentialsRejected() {
        credentialsRejected = true
        stopPeriodicCheck()

        val activity = resumedActivity?.get() ?: return
        // Der Sperrscreen schließt sich selbst, der Hinweis folgt beim nächsten Resume
        if (activity is NoConnectionActivity) return

        showRecoveryPrompt(activity)
    }

    /**
     * Einstiegspunkt für die Kontowiederherstellung. Eine eigene Wiederherstellung
     * gibt es noch nicht: Bis dahin bleibt es bei diesem Hinweis, der weder Retries
     * auslöst noch ein neues Konto anlegt.
     */
    private fun showRecoveryPrompt(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (recoveryDialog?.isShowing == true && recoveryDialogOwner?.get() === activity) return
        recoveryDialog?.dismiss()

        recoveryDialogOwner = WeakReference(activity)
        recoveryDialog = AlertDialog.Builder(activity)
            .setTitle("Anmeldung nicht möglich")
            .setMessage(
                "Der Server hat deine gespeicherte Anmeldung abgelehnt. " +
                    "Es wurde kein neues Konto angelegt."
            )
            .setCancelable(false)
            .setPositiveButton("Erneut versuchen") { _, _ ->
                credentialsRejected = false
                checkServer(respectThrottle = false)
                startPeriodicCheck()
            }
            .setNegativeButton("App beenden") { _, _ -> activity.finishAffinity() }
            .show()
    }
}
