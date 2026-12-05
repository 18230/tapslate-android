package com.gaoqi.screentranslator

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import com.gaoqi.screentranslator.ui.Design

/** Gives non-UI code (providers, errors) the app's localized strings; follows the system language and theme. */
class App : Application() {
    companion object {
        lateinit var ctx: Context
            private set
        fun str(id: Int, vararg args: Any): String = ctx.getString(id, *args)
    }

    override fun attachBaseContext(base: Context) { super.attachBaseContext(AppLocale.wrap(base)) }

    override fun onCreate() {
        super.onCreate()
        ctx = this
        Design.update(this)
        Thread { com.gaoqi.screentranslator.translate.llm.PaddleOcr.warm() }.start()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Design.update(this)
    }
}
