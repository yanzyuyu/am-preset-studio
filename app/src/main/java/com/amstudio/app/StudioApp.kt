package com.amstudio.app

import android.app.Application

class StudioApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashGuard.install(this)
    }
}
