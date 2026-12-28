package com.hishamsiam.appguard

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.ensureChannel(this)
        SyncJob.schedule(this)
    }
}
