package app.photg

import android.app.Application
import app.photg.sync.SyncScheduler
import app.photg.tg.TdClient

class PhoTgApp : Application() {
    override fun onCreate() {
        super.onCreate()
        TdClient.get(this)
        SyncScheduler.apply(this)
    }
}
