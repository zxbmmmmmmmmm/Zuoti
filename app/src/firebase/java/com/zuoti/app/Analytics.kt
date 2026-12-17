package com.zuoti.app

import android.content.Context
import android.os.Bundle
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics

internal object Analytics {
    private var analytics: FirebaseAnalytics? = null
    private var crashes: FirebaseCrashlytics? = null

    fun initialize(context: Context) {
        analytics = runCatching { FirebaseAnalytics.getInstance(context) }.getOrNull()
        crashes = runCatching { FirebaseCrashlytics.getInstance() }.getOrNull()
    }

    fun screen(name: String) {
        event(FirebaseAnalytics.Event.SCREEN_VIEW,
            FirebaseAnalytics.Param.SCREEN_NAME to name,
            FirebaseAnalytics.Param.SCREEN_CLASS to "MainActivity")
        crashes?.setCustomKey("current_screen", name)
    }

    // Only pass fixed labels and enum values, never route arguments or user content.
    fun event(name: String, vararg params: Pair<String, String>) {
        analytics?.logEvent(name, Bundle().apply {
            for ((key, value) in params) putString(key, value)
        })
    }
}
