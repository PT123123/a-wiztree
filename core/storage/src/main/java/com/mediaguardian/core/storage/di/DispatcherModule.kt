package com.mediaguardian.core.storage.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DispatcherModule {

    /**
     * Single-threaded on purpose. A recursive walk issues thousands of stat calls; letting two
     * threads hammer one flash volume is measurably slower than a serial readdir loop.
     */
    @Provides
    @Singleton
    @ScanDispatcher
    fun scanDispatcher(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    @Provides
    @IoDispatcher
    fun ioDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @ComputeDispatcher
    fun computeDispatcher(): CoroutineDispatcher = Dispatchers.Default

    @Provides
    @Singleton
    @ScanScope
    fun scanScope(@ScanDispatcher dispatcher: CoroutineDispatcher): CoroutineScope =
        CoroutineScope(SupervisorJob() + dispatcher)
}

@Retention(AnnotationRetention.BINARY)
@Qualifier
annotation class ScanScope
