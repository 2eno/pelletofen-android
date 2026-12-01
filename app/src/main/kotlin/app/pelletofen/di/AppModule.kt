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
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, "pelletofen.db").build()

    @Provides
    @Singleton
    fun demoBackend(clock: Clock): DemoBackend = DemoBackend(clock)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ListenerModule {
    @Multibinds
    abstract fun readingListeners(): Set<ReadingListener>
}
