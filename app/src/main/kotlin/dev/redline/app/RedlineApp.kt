package dev.redline.app

import android.app.Application

class RedlineApp : Application() {
    val hub by lazy { TelemetryHub(this) }
}

val android.content.Context.hub: TelemetryHub get() = (applicationContext as RedlineApp).hub
