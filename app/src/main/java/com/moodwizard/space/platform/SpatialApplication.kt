package com.moodwizard.space.platform

import android.app.Application
import com.moodwizard.space.mainApp
import com.pico.spatial.ui.foundation.dsl.launch

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        com.moodwizard.space.Magic.init(this)
        launch(::mainApp)
    }
}
