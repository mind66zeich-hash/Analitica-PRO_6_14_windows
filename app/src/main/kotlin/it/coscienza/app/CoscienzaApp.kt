package it.coscienza.app

import android.app.Application

class CoscienzaApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        DmnScheduler.apply(this, container.config)
    }
}
