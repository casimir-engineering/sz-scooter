package com.intuition.szscooter

import android.app.Application
import com.intuition.szscooter.ride.RideController

class App : Application() {
    lateinit var controller: Controller
        private set

    override fun onCreate() {
        super.onCreate()
        controller = RideController(this)
    }
}
