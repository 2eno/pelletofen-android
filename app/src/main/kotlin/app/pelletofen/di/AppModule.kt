package app.pelletofen.di

import android.content.Context
import androidx.room.Room
import app.pelletofen.core.demo.DemoBackend
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.repo.ReadingListener
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import java.time.Clock
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    fun clock(): Clock = app.pelletofen.util.DeviceClock()

    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(@ApplicationContext context: Context): CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            // an error in background work is recorded instead of killing the app
            kotlinx.coroutines.CoroutineExceptionHandler { _, e -> app.pelletofen.util.CrashReporter.recordNonFatal(context, e) },
    )

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, "pelletofen.db").build()

    @Provides
    fun repositoryTiming(): app.pelletofen.data.repo.RepositoryTiming = app.pelletofen.data.repo.RepositoryTiming()

    @Provides
    @Singleton
    fun demoBackend(clock: Clock): DemoBackend = DemoBackend(clock)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ListenerModule {
    @Multibinds
    abstract fun readingListeners(): Set<ReadingListener>

    @dagger.Binds
    @dagger.multibindings.IntoSet
    abstract fun alertMonitor(monitor: app.pelletofen.notify.AlertMonitor): ReadingListener

    @dagger.Binds
    @dagger.multibindings.IntoSet
    abstract fun historyRecorder(recorder: app.pelletofen.data.history.HistoryRecorder): ReadingListener

    @dagger.Binds
    @dagger.multibindings.IntoSet
    abstract fun widgetUpdater(updater: app.pelletofen.widget.WidgetUpdater): ReadingListener
}

@Module
@InstallIn(SingletonComponent::class)
object CloudModule {
    @Provides
    @Singleton
    fun secretStore(store: app.pelletofen.data.secure.TinkSecretStore): app.pelletofen.data.secure.SecretStore = store

    @Provides
    @Singleton
    fun cloudClientFactory(
        secrets: app.pelletofen.data.secure.SecretStore,
        clock: Clock,
        log: app.pelletofen.util.DebugLog,
    ): app.pelletofen.data.repo.CloudClientFactory = app.pelletofen.data.repo.BackendProvider.defaultFactory(secrets, clock, log)
}
