package com.aerospeed.flight

import android.app.Application
import com.aerospeed.flight.service.DiagnosticsLogger
import com.aerospeed.flight.service.TelemetryStore

class AeroSpeedApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DiagnosticsLogger.init(this)
        TelemetryStore.init(this)
    }
}
