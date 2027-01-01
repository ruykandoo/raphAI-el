package com.raphael.ondevice

import android.app.Application
import android.util.Log
import timber.log.Timber

class RaphAIelApplication : Application() {
    override fun onCreate() {
        super.onCreate()

        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        } else {
            Timber.plant(CrashReportingTree())
        }

        Log.i("RaphAIel", "Application started")
    }

    private class CrashReportingTree : Timber.Tree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            if (priority == Log.ERROR) {
                // TODO: Send to crash reporting (Sentry, etc.)
            }
        }
    }
}