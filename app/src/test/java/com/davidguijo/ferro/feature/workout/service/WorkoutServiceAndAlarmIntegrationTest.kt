package com.davidguijo.ferro.feature.workout.service

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.PowerManager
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
import com.davidguijo.ferro.core.domain.model.WorkoutWithExercises
import com.davidguijo.ferro.core.domain.repository.ActiveRestTimerStore
import com.davidguijo.ferro.core.domain.repository.SettingsRepository
import com.davidguijo.ferro.feature.workout.ActiveWorkoutManager
import com.davidguijo.ferro.feature.workout.WorkoutNotificationController
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WorkoutServiceAndAlarmIntegrationTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Application
    private lateinit var database: FerroDatabase
    private lateinit var clock: FixedMutableClock

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = RuntimeEnvironment.getApplication()
        database = createInMemoryFerroDatabase(testDispatcher)
        clock = FixedMutableClock(1_000_000L)
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `RestTimerAlarmScheduler programa exacta o degrada a setAndAllowWhileIdle y cancela`() {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val shadowAlarmManager = shadowOf(alarmManager)
        val scheduler = RestTimerAlarmScheduler(context)

        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        assertTrue(scheduler.canScheduleExactAlarms())
        scheduler.schedule(workoutId = "w-1", workoutName = "Torso", endAtMillis = 1_090_000L)
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
        assertTrue(shadowAlarmManager.scheduledAlarms.single().allowWhileIdle)

        scheduler.cancel()
        assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())

        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertFalse(scheduler.canScheduleExactAlarms())
        scheduler.schedule(workoutId = "w-1", workoutName = "Torso", endAtMillis = 1_090_000L)
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
        assertTrue(shadowAlarmManager.scheduledAlarms.single().allowWhileIdle)
    }

    @Test
    fun `RestTimerAlertNotifier respeta permiso de notificaciones, canal de sonido y pantalla visible`() {
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val shadowNotificationManager = shadowOf(notificationManager)
        val powerManager = context.getSystemService(PowerManager::class.java)
        shadowOf(powerManager).setIsInteractive(false)

        val factory = WorkoutNotificationFactory(context, clock)
        val notifier = RestTimerAlertNotifier(context, factory, CoroutineScope(SupervisorJob() + testDispatcher))

        // Sin permiso POST_NOTIFICATIONS no publica notificación ni lanza excepción
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notifier.notifyRestFinished(
            workoutName = "Pierna",
            settings = Settings(timerSoundEnabled = true, timerVibrationEnabled = true),
            isWorkoutScreenVisible = false
        )
        assertTrue(shadowNotificationManager.allNotifications.isEmpty())

        // Con permiso y sonido activo publica en el canal con sonido
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notifier.notifyRestFinished(
            workoutName = "Pierna",
            settings = Settings(timerSoundEnabled = true, timerVibrationEnabled = false),
            isWorkoutScreenVisible = false
        )
        assertEquals(
            WorkoutNotificationChannels.CHANNEL_REST_FINISHED_SOUND,
            shadowNotificationManager.allNotifications.last().channelId
        )

        // Con sonido desactivado publica en el canal silencioso
        notifier.notifyRestFinished(
            workoutName = "Pierna",
            settings = Settings(timerSoundEnabled = false, timerVibrationEnabled = false),
            isWorkoutScreenVisible = false
        )
        assertEquals(
            WorkoutNotificationChannels.CHANNEL_REST_FINISHED_SILENT,
            shadowNotificationManager.allNotifications.last().channelId
        )

        // En primer plano con pantalla interactiva suprime la notificación
        notificationManager.cancelAll()
        shadowOf(powerManager).setIsInteractive(true)
        notifier.notifyRestFinished(
            workoutName = "Pierna",
            settings = Settings(timerSoundEnabled = false, timerVibrationEnabled = false),
            isWorkoutScreenVisible = true
        )
        assertTrue(shadowNotificationManager.allNotifications.isEmpty())
    }

    @Test
    fun `WorkoutNotificationFactory configura cronometro ascendente y cuenta atras con acciones en descanso`() {
        val factory = WorkoutNotificationFactory(context, clock)
        val workout =
            WorkoutWithExercises(
                workout =
                    com.davidguijo.ferro.core.domain.model.Workout(
                        id = "w-notif",
                        name = "Empuje",
                        routineId = null,
                        startedAt = 900_000L,
                        endedAt = null,
                        notes = "",
                        status = com.davidguijo.ferro.core.domain.model.WorkoutStatus.IN_PROGRESS,
                        createdAt = 900_000L,
                        updatedAt = 900_000L
                    ),
                exercises = emptyList()
            )

        val ongoingWithoutRest = factory.buildOngoingNotification(workout, restTimer = null)
        assertTrue(ongoingWithoutRest.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertFalse(ongoingWithoutRest.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(0, ongoingWithoutRest.actions?.size ?: 0)

        val activeRest =
            RestTimerState(
                workoutId = "w-notif",
                exerciseId = null,
                startedAtMillis = 980_000L,
                endAtMillis = 1_070_000L,
                totalDurationSeconds = 90
            )
        val ongoingWithRest = factory.buildOngoingNotification(workout, restTimer = activeRest)
        assertTrue(ongoingWithRest.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(ongoingWithRest.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(2, ongoingWithRest.actions?.size ?: 0)
    }

    @Test
    fun `ActiveWorkoutService restaura entreno con intent nulo, detiene si esta vacio y maneja acciones`() =
        runTest(testDispatcher) {
            val workoutRepository = RoomWorkoutRepository(database.workoutDao(), clock)
            val routineRepository = RoomRoutineRepository(database.routineDao(), clock)
            val personalRecordRepository =
                RoomPersonalRecordRepository(
                    personalRecordDao = database.personalRecordDao(),
                    workoutDao = database.workoutDao(),
                    exerciseDao = database.exerciseDao(),
                    clock = clock
                )
            val settingsRepository = FakeSettingsRepository(Settings())
            val restTimerStore = FakeRestTimerStore()
            val manager1 =
                createManager(
                    workoutRepository = workoutRepository,
                    routineRepository = routineRepository,
                    personalRecordRepository = personalRecordRepository,
                    settingsRepository = settingsRepository,
                    restTimerStore = restTimerStore,
                    scope = backgroundScope
                )
            val started = manager1.startEmptyWorkout("Fuerza")
            manager1.startManualRestTimer(durationSeconds = 90)

            // Nuevo manager simulando reinicio del proceso por el sistema (intent == null)
            val manager2 =
                createManager(
                    workoutRepository = workoutRepository,
                    routineRepository = routineRepository,
                    personalRecordRepository = personalRecordRepository,
                    settingsRepository = settingsRepository,
                    restTimerStore = restTimerStore,
                    scope = backgroundScope
                )
            val serviceController = Robolectric.buildService(ActiveWorkoutService::class.java)
            val service = serviceController.get()
            service.activeWorkoutManager = manager2
            service.notificationFactory = WorkoutNotificationFactory(context, clock)
            service.clock = clock

            val startMode = service.onStartCommand(null, 0, 1)
            assertEquals(Service.START_STICKY, startMode)
            assertNotNull(manager2.state.value.workout)
            assertEquals(started.workout.id, manager2.state.value.workout?.workout?.id)
            assertNotNull(shadowOf(service).lastForegroundNotification)
            assertFalse(shadowOf(service).isStoppedBySelf)

            // Acción +15 s aumenta el descanso activo
            val beforeAddEnd = manager2.state.value.restTimer!!.endAtMillis
            service.onStartCommand(
                Intent(context, ActiveWorkoutService::class.java).apply {
                    action = ActiveWorkoutService.ACTION_REST_ADD_15
                },
                0,
                2
            )
            assertEquals(beforeAddEnd + 15_000L, manager2.state.value.restTimer?.endAtMillis)

            // Acción Saltar limpia el descanso activo
            service.onStartCommand(
                Intent(context, ActiveWorkoutService::class.java).apply {
                    action = ActiveWorkoutService.ACTION_REST_SKIP
                },
                0,
                3
            )
            assertNull(manager2.state.value.restTimer)
            service.onDestroy()

            // Sin entreno activo en Room, el servicio se detiene limpiamente
            manager2.discardActiveWorkout()
            val emptyManager =
                createManager(
                    workoutRepository = workoutRepository,
                    routineRepository = routineRepository,
                    personalRecordRepository = personalRecordRepository,
                    settingsRepository = settingsRepository,
                    restTimerStore = restTimerStore,
                    scope = backgroundScope
                )
            val emptyService = Robolectric.buildService(ActiveWorkoutService::class.java).get()
            emptyService.activeWorkoutManager = emptyManager
            emptyService.notificationFactory = WorkoutNotificationFactory(context, clock)
            emptyService.clock = clock
            emptyService.onStartCommand(null, 0, 1)
            assertTrue(shadowOf(emptyService).isStoppedBySelf)
            emptyService.onDestroy()
        }

    private fun createManager(
        workoutRepository: RoomWorkoutRepository,
        routineRepository: RoomRoutineRepository,
        personalRecordRepository: RoomPersonalRecordRepository,
        settingsRepository: SettingsRepository,
        restTimerStore: ActiveRestTimerStore,
        scope: CoroutineScope
    ): ActiveWorkoutManager = ActiveWorkoutManager(
        workoutRepository = workoutRepository,
        routineRepository = routineRepository,
        personalRecordRepository = personalRecordRepository,
        settingsRepository = settingsRepository,
        activeRestTimerStore = restTimerStore,
        notificationController = NoOpController(),
        clock = clock,
        scope = scope
    )

    private class FixedMutableClock(private var millis: Long) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = Instant.ofEpochMilli(millis)

        override fun millis(): Long = millis
    }

    private class FakeSettingsRepository(initial: Settings) : SettingsRepository {
        private val flow = MutableStateFlow(initial)

        override fun observeSettings(): Flow<Settings> = flow

        override suspend fun setLanguage(language: AppLanguage) = Unit

        override suspend fun setWeightUnit(unit: WeightUnit) = Unit

        override suspend fun setThemeMode(mode: ThemeMode) = Unit

        override suspend fun setDefaultRestSeconds(seconds: Int) = Unit

        override suspend fun setFirstDayOfWeek(dayOfWeek: DayOfWeek) = Unit

        override suspend fun setTimerSoundEnabled(enabled: Boolean) = Unit

        override suspend fun setTimerVibrationEnabled(enabled: Boolean) = Unit
    }

    private class FakeRestTimerStore : ActiveRestTimerStore {
        var value: RestTimerState? = null

        override suspend fun load(): RestTimerState? = value

        override suspend fun save(state: RestTimerState?) {
            value = state
        }
    }

    private class NoOpController : WorkoutNotificationController {
        override fun syncWorkoutNotification(workout: WorkoutWithExercises, restTimer: RestTimerState?) = Unit

        override fun stopWorkoutNotification() = Unit

        override fun scheduleRestAlarm(workoutId: String, workoutName: String, endAtMillis: Long) = Unit

        override fun cancelRestAlarm() = Unit

        override fun notifyRestFinished(workoutName: String, settings: Settings, isWorkoutScreenVisible: Boolean) = Unit

        override fun cancelRestFinishedNotification() = Unit

        override fun canScheduleExactAlarms(): Boolean = true
    }
}
