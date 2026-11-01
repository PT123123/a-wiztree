package com.mediaguardian.core.data.di

import android.content.Context
import androidx.room.Room
import com.mediaguardian.core.data.db.MediaGuardianDatabase
import com.mediaguardian.core.storage.di.IoDispatcher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun database(
        @ApplicationContext context: Context,
    ): MediaGuardianDatabase = Room.databaseBuilder(context, MediaGuardianDatabase::class.java, MediaGuardianDatabase.NAME)
        // No destructive fallback on purpose: an unhandled version has to fail at open rather than
        // silently drop the scan index and the trash rows the recycle bin restores from.
        .addMigrations(*MediaGuardianDatabase.MIGRATIONS)
        .build()

    @Provides
    fun scanRunDao(db: MediaGuardianDatabase) = db.scanRunDao()

    @Provides
    fun fileNodeDao(db: MediaGuardianDatabase) = db.fileNodeDao()

    @Provides
    fun trashDao(db: MediaGuardianDatabase) = db.trashDao()

    @Provides
    fun mediaInsightDao(db: MediaGuardianDatabase) = db.mediaInsightDao()

    @Provides
    fun clusterGroupDao(db: MediaGuardianDatabase) = db.clusterGroupDao()

    @Provides
    @Singleton
    @DatabaseScope
    fun databaseScope(@IoDispatcher dispatcher: CoroutineDispatcher): CoroutineScope =
        CoroutineScope(SupervisorJob() + dispatcher)
}

@Retention(AnnotationRetention.BINARY)
@Qualifier
annotation class DatabaseScope
