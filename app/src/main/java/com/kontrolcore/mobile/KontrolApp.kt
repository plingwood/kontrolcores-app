package com.kontrolcore.mobile

import android.app.Application

class KontrolApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
        Settings.applyTheme()
        Store.init(this)
        Diag.init(this)
        Notifier.ensureChannels(this)
    }
}
