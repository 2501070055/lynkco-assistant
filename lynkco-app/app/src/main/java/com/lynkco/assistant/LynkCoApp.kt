package com.lynkco.assistant

import android.app.Application
import com.lynkco.assistant.data.SessionStore
import com.lynkco.assistant.util.Notifier
import com.lynkco.assistant.worker.AutoSignWorker

class LynkCoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.ensureChannel(this)
        val session = SessionStore(this).load()
        if (session.autoSignEnabled && session.uaaToken.isNotBlank()) {
            AutoSignWorker.schedule(this, true, session.autoSignHour, session.autoSignMinute)
        }
    }
}
