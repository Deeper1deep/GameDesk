package com.deeper.gamedesk

import android.app.Application
import com.deeper.gamedesk.data.AppContainer

class GameDeskApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        container.start()
    }
}
