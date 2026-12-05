package com.davidguijo.ferro.feature.workout.service

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.davidguijo.ferro.core.domain.RestTimerState
import com.davidguijo.ferro.core.domain.model.Workout
import com.davidguijo.ferro.core.domain.model.WorkoutStatus
import com.davidguijo.ferro.core.domain.model.WorkoutWithExercises
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pruebas instrumentadas en dispositivo/emulador para los canales de notificación,
 * construcción de notificaciones de entreno/descanso y programación segura de alarmas.
 */
@RunWith(AndroidJUnit4::class)
class WorkoutNotificationAndAlarmInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun ensureCreatedRegistersAllWorkoutAndRestChannels() {
        WorkoutNotificationChannels.ensureCreated(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        assertNotNull(manager.getNotificationChannel(WorkoutNotificationChannels.CHANNEL_ACTIVE_WORKOUT))
        assertNotNull(manager.getNotificationChannel(WorkoutNotificationChannels.CHANNEL_REST_FINISHED_SOUND))
        assertNotNull(manager.getNotificationChannel(WorkoutNotificationChannels.CHANNEL_REST_FINISHED_SILENT))
    }

    @Test
    fun alarmSchedulerSchedulesAndCancelsWithoutSecurityException() {
        val scheduler = RestTimerAlarmScheduler(context)
        val triggerAt = System.currentTimeMillis() + 60_000L
        scheduler.schedule(workoutId = "inst-w1", workoutName = "Torso", endAtMillis = triggerAt)
        scheduler.cancel()
    }

    @Test
    fun notificationFactoryBuildsOngoingAndCountdownNotifications() {
        val clock = Clock.fixed(Instant.ofEpochMilli(1_000_000L), ZoneOffset.UTC)
        val factory = WorkoutNotificationFactory(context, clock)
        val workout =
            WorkoutWithExercises(
                workout =
                    Workout(
                        id = "inst-w1",
                        name = "Torso",
                        routineId = null,
                        startedAt = 950_000L,
                        endedAt = null,
                        notes = "",
                        status = WorkoutStatus.IN_PROGRESS,
                        createdAt = 950_000L,
                        updatedAt = 950_000L
                    ),
                exercises = emptyList()
            )

        val sessionNotif = factory.buildOngoingNotification(workout, restTimer = null)
        assertTrue(sessionNotif.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertFalse(sessionNotif.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))

        val restNotif =
            factory.buildOngoingNotification(
                workout,
                restTimer =
                    RestTimerState(
                        workoutId = "inst-w1",
                        exerciseId = null,
                        startedAtMillis = 990_000L,
                        endAtMillis = 1_080_000L,
                        totalDurationSeconds = 90
                    )
            )
        assertTrue(restNotif.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(2, restNotif.actions?.size ?: 0)
    }
}
