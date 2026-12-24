package com.smworklair.betanex

import android.app.Application
import com.smworklair.betanex.di.appModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class BetaNexApp : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@BetaNexApp)
            modules(appModule)
        }
    }
}
