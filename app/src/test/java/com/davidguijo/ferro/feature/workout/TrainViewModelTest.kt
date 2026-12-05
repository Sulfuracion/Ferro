package com.davidguijo.ferro.feature.workout

import android.app.Application
import app.cash.turbine.test
import com.davidguijo.ferro.core.data.local.FerroDatabase
import com.davidguijo.ferro.core.data.local.createInMemoryFerroDatabase
import com.davidguijo.ferro.core.data.repository.RoomExerciseRepository
import com.davidguijo.ferro.core.data.repository.RoomPersonalRecordRepository
import com.davidguijo.ferro.core.data.repository.RoomRoutineRepository
import com.davidguijo.ferro.core.data.repository.RoomWorkoutRepository
import com.davidguijo.ferro.core.domain.RestTimerState
import com.davidguijo.ferro.core.domain.WeightUnit
import com.davidguijo.ferro.core.domain.model.AppLanguage
import com.davidguijo.ferro.core.domain.model.Settings
import com.davidguijo.ferro.core.domain.model.ThemeMode
import com.davidguijo.ferro.core.domain.model.Workout
import com.davidguijo.ferro.core.domain.model.WorkoutStatus
import com.davidguijo.ferro.core.domain.model.WorkoutWithExercises
import com.davidguijo.ferro.core.domain.repository.ActiveRestTimerStore
import com.davidguijo.ferro.core.domain.repository.SettingsRepository
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TrainViewModelTest {
    private val utc = ZoneOffset.UTC
    private var database: FerroDatabase? = null

    @After
    fun tearDown() {
        database?.close()
        database = null
        Dispatchers.resetMain()
    }

    @Test
    fun `TrainViewModel actualiza racha y entrenos semanales al cruzar inicio de semana y al reanudar`() = runTest {
        val localDispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(localDispatcher)
        val testDb = createInMemoryFerroDatabase(localDispatcher).also { database = it }

        val saturdayMorning = LocalDateTime.of(2026, 11, 21, 10, 0, 0).toInstant(utc).toEpochMilli()
        val sundayBeforeMidnight = LocalDateTime.of(2026, 11, 22, 23, 59, 59).toInstant(utc).toEpochMilli()
        val mondayAfterMidnight = LocalDateTime.of(2026, 11, 23, 0, 0, 1).toInstant(utc).toEpochMilli()
        val nextMondayMorning = LocalDateTime.of(2026, 11, 30, 8, 0, 0).toInstant(utc).toEpochMilli()

        val mutableClock = MutableTrainClock(sundayBeforeMidnight, utc)
        val exerciseRepository = RoomExerciseRepository(testDb.exerciseDao(), mutableClock)
        val routineRepository = RoomRoutineRepository(testDb.routineDao(), mutableClock)
        val workoutRepository = RoomWorkoutRepository(testDb.workoutDao(), mutableClock)
        val personalRecordRepository =
            RoomPersonalRecordRepository(
                personalRecordDao = testDb.personalRecordDao(),
                workoutDao = testDb.workoutDao(),
                exerciseDao = testDb.exerciseDao(),
                clock = mutableClock
            )
        val settingsRepository = FakeSettingsRepository(Settings(firstDayOfWeek = DayOfWeek.MONDAY))
        val activeWorkoutManager =
            ActiveWorkoutManager(
                workoutRepository = workoutRepository,
                routineRepository = routineRepository,
                personalRecordRepository = personalRecordRepository,
                settingsRepository = settingsRepository,
                activeRestTimerStore = NoOpRestTimerStore(),
                notificationController = NoOpNotificationController(),
                clock = mutableClock,
                scope = CoroutineScope(SupervisorJob() + localDispatcher)
            )

        workoutRepository.upsertWorkout(
            Workout(
                id = "w-sat-streak",
                name = "Empuje",
                routineId = null,
                startedAt = saturdayMorning,
                endedAt = saturdayMorning + 3_600_000L,
                notes = "",
                status = WorkoutStatus.COMPLETED,
                createdAt = saturdayMorning,
                updatedAt = saturdayMorning
            )
        )

        val viewModel =
            TrainViewModel(
                routineRepository = routineRepository,
                exerciseRepository = exerciseRepository,
                settingsRepository = settingsRepository,
                workoutRepository = workoutRepository,
                activeWorkoutManager = activeWorkoutManager,
                clock = mutableClock,
                zoneId = utc,
                systemLanguageProvider = { "es" }
            )

        viewModel.uiState.test {
            var sundayState = awaitItem()
            while (sundayState.workoutsThisWeek != 1) {
                sundayState = awaitItem()
            }
            assertEquals(1, sundayState.workoutsThisWeek)
            assertEquals(1, sundayState.consecutiveWeeks)

            // Cruce automático de medianoche domingo -> lunes: la semana en curso pasa a 0 entrenos (racha vigente=1)
            mutableClock.setMillis(mondayAfterMidnight)
            testScheduler.advanceTimeBy(1_000L)
            testScheduler.runCurrent()

            var mondayState = awaitItem()
            while (mondayState.workoutsThisWeek != 0) {
                mondayState = awaitItem()
            }
            assertEquals(0, mondayState.workoutsThisWeek)
            assertEquals(1, mondayState.consecutiveWeeks)

            // Al reanudar la pantalla la semana siguiente sin haber entrenado, la racha cae a 0
            mutableClock.setMillis(nextMondayMorning)
            viewModel.refreshForCurrentDate()

            var expiredStreakState = awaitItem()
            while (expiredStreakState.consecutiveWeeks != 0) {
                expiredStreakState = awaitItem()
            }
            assertEquals(0, expiredStreakState.workoutsThisWeek)
            assertEquals(0, expiredStreakState.consecutiveWeeks)

            cancelAndIgnoreRemainingEvents()
        }
    }

    private class MutableTrainClock(private var currentMillis: Long, private val zone: ZoneId) : Clock() {
        fun setMillis(millis: Long) {
            currentMillis = millis
        }

        override fun getZone(): ZoneId = zone

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = Instant.ofEpochMilli(currentMillis)

        override fun millis(): Long = currentMillis
    }

    private class FakeSettingsRepository(initial: Settings) : SettingsRepository {
        private val state = MutableStateFlow(initial)

        override fun observeSettings(): Flow<Settings> = state

        override suspend fun setLanguage(language: AppLanguage) = Unit

        override suspend fun setWeightUnit(unit: WeightUnit) = Unit

        override suspend fun setThemeMode(mode: ThemeMode) = Unit

        override suspend fun setDefaultRestSeconds(seconds: Int) = Unit

        override suspend fun setFirstDayOfWeek(dayOfWeek: DayOfWeek) = Unit

        override suspend fun setTimerSoundEnabled(enabled: Boolean) = Unit

        override suspend fun setTimerVibrationEnabled(enabled: Boolean) = Unit
    }

    private class NoOpRestTimerStore : ActiveRestTimerStore {
        override suspend fun load(): RestTimerState? = null

        override suspend fun save(state: RestTimerState?) = Unit
    }

    private class NoOpNotificationController : WorkoutNotificationController {
        override fun syncWorkoutNotification(workout: WorkoutWithExercises, restTimer: RestTimerState?) = Unit

        override fun stopWorkoutNotification() = Unit

        override fun scheduleRestAlarm(workoutId: String, workoutName: String, endAtMillis: Long) = Unit

        override fun cancelRestAlarm() = Unit

        override fun notifyRestFinished(workoutName: String, settings: Settings, isWorkoutScreenVisible: Boolean) = Unit

        override fun cancelRestFinishedNotification() = Unit

        override fun canScheduleExactAlarms(): Boolean = true
    }
}
