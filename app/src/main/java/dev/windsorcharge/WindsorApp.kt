package dev.windsorcharge

import android.app.Application
import android.content.Context
import dev.windsorcharge.data.WindsorDatabase
import dev.windsorcharge.mg.FakeCarSource
import dev.windsorcharge.mg.MgCarSource
import dev.windsorcharge.notify.Notifier
import dev.windsorcharge.settings.SecureStore
import dev.windsorcharge.settings.SettingsStore
import dev.windsorcharge.sync.SyncEngine
import dev.windsorcharge.widget.WidgetUpdater
import dev.windsorcharge.work.PollScheduler
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Hand-wired dependencies: one of each per process. */
class AppGraph(private val context: Context) {
    val db = WindsorDatabase.create(context)
    val settings = SettingsStore(context)
    val secure = SecureStore(context)
    val notifier = Notifier(context)
    val mgSource = MgCarSource(secure, db.dao())
    val fakeSource = FakeCarSource(db.dao()) { ZoneId.systemDefault() }
    val engine = SyncEngine(db, settings, secure, mgSource, fakeSource, notifier, onRecorded = { WidgetUpdater.update(context) })
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}

class WindsorApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        graph.notifier.createChannels()
        graph.scope.launch {
            graph.secure.init()
            PollScheduler.ensureWatchdog(this@WindsorApp)
            PollScheduler.ensureRunning(this@WindsorApp)
            WidgetUpdater.update(this@WindsorApp)
        }
    }
}
