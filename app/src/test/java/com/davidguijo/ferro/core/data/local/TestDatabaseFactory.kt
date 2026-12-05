package com.davidguijo.ferro.core.data.local

import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import org.robolectric.RuntimeEnvironment

internal fun createInMemoryFerroDatabase(queryCoroutineContext: CoroutineContext = Dispatchers.IO): FerroDatabase =
    Room.inMemoryDatabaseBuilder<FerroDatabase>(RuntimeEnvironment.getApplication())
        .setDriver(AndroidSQLiteDriver())
        .setQueryCoroutineContext(queryCoroutineContext)
        .build()
