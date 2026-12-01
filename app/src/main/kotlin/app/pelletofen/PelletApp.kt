package app.pelletofen

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import app.pelletofen.notify.Notifier
import app.pelletofen.util.CrashReporter
import app.pelletofen.work.WorkScheduler
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class PelletApp :
    Application(),
    Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory

    @Inject lateinit var notifier: Notifier

    @Inject lateinit var work: WorkScheduler

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        // first, so that even crashes during start-up are recorded
        CrashReporter.install(this)
        super.onCreate()
        notifier.createChannels()
        // catch up missed schedule actions once at start and set the next alarm
        work.runSchedulesNow("app start")
        work.ensurePeriodic()
    }
}
