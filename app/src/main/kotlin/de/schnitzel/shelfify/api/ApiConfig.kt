package de.schnitzel.shelfify.api

import android.content.Context
import android.content.pm.ApplicationInfo

object ApiConfig {
    private const val PRODUCTION_URL = "https://shelfify.iloveschnitzel09.de"

    // Nur für lokale Entwicklung: wird ausschließlich in debuggable Builds benutzt
    // (mit Testzugangsdaten, nie mit echten Tokens).
    private const val DEVELOPMENT_URL = "http://192.168.0.102:8080"

    @Volatile
    var BASE_URL: String = PRODUCTION_URL
        private set

    /** Muss in Application.onCreate() vor dem ersten Request aufgerufen werden. */
    fun init(context: Context) {
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        BASE_URL = if (debuggable) DEVELOPMENT_URL else PRODUCTION_URL
    }
}
