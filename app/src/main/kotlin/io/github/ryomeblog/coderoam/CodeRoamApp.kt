package io.github.ryomeblog.coderoam

import android.app.Application

class CodeRoamApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
