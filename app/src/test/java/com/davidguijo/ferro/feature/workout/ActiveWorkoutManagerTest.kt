package com.davidguijo.ferro.feature.workout

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.davidguijo.ferro.core.data.local.ExerciseDaoTest
import com.davidguijo.ferro.core.data.local.FerroDatabase
import com.davidguijo.ferro.core.data.local.createInMemoryFerroDatabase
import com.davidguijo.ferro.core.data.local.entity.PersonalRecordEntity
import com.davidguijo.ferro.core.data.mapper.toEntity
import com.davidguijo.ferro.core.data.repository.RoomExerciseRepository
import com.davidguijo.ferro.core.data.repository.RoomPersonalRecordRepository
import com.davidguijo.ferro.core.data.repository.RoomRoutineRepository
import com.davidguijo.ferro.core.data.repository.RoomWorkoutRepository
import com.davidguijo.ferro.core.domain.IncompleteSetsStrategy
import com.davidguijo.ferro.core.domain.RestTimer
import com.davidguijo.ferro.core.domain.RestTimerState
import com.davidguijo.ferro.core.domain.WeightUnit
import com.davidguijo.ferro.core.domain.model.AppLanguage
import com.davidguijo.ferro.core.domain.model.RecordType
import com.davidguijo.ferro.core.domain.model.Routine
import com.davidguijo.ferro.core.domain.model.RoutineExercise
import com.davidguijo.ferro.core.domain.model.RoutineExerciseWithSets
import com.davidguijo.ferro.core.domain.model.RoutineSet
import com.davidguijo.ferro.core.domain.model.RoutineWithExercises
import com.davidguijo.ferro.core.domain.model.SetType
import com.davidguijo.ferro.core.domain.model.Settings
import com.davidguijo.ferro.core.domain.model.ThemeMode
import com.davidguijo.ferro.core.domain.model.TrackingType
import com.davidguijo.ferro.core.domain.model.Workout
import com.davidguijo.ferro.core.domain.model.WorkoutExercise
import com.davidguijo.ferro.core.domain.model.WorkoutExerciseWithSets
import com.davidguijo.ferro.core.domain.model.WorkoutSet
import com.davidguijo.ferro.core.domain.model.WorkoutStatus
import com.davidguijo.ferro.core.domain.model.WorkoutWithExercises
import com.davidguijo.ferro.core.domain.repository.ActiveRestTimerStore
import com.davidguijo.ferro.core.domain.repository.SettingsRepository
import com.davidguijo.ferro.core.domain.repository.WorkoutRepository
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ActiveWorkoutManagerTest {
    private lateinit var database: FerroDatabase
    private lateinit var exerciseRepository: RoomExerciseRepository
    private lateinit var routineRepository: RoomRoutineRepository
    private lateinit var workoutRepository: RoomWorkoutRepository
    private lateinit var personalRecordRepository: RoomPersonalRecordRepository
    private lateinit var settingsRepository: FakeSettingsRepository
    private lateinit var restTimerStore: FakeActiveRestTimerStore
    private lateinit var notificationController: FakeWorkoutNotificationController
    private lateinit var clock: MutableFakeClock

    @Before
    fun setUp() {
        database = createInMemoryFerroDatabase()
        clock = MutableFakeClock(100_000L)
        exerciseRepository = RoomExerciseRepository(database.exerciseDao(), clock)
        routineRepository = RoomRoutineRepository(database.routineDao(), clock)
        workoutRepository = RoomWorkoutRepository(database.workoutDao(), clock)
        personalRecordRepository =
            RoomPersonalRecordRepository(
                personalRecordDao = database.personalRecordDao(),
                workoutDao = database.workoutDao(),
                exerciseDao = database.exerciseDao(),
                clock = clock
            )
        settingsRepository = FakeSettingsRepository(Settings(defaultRestSeconds = 90))
        restTimerStore = FakeActiveRestTimerStore()
        notificationController = FakeWorkoutNotificationController()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `recuperacion de entreno en curso conserva series, placeholders, anterior y descanso`() =
        runTest(UnconfinedTestDispatcher()) {
            seedSampleExercisesAndHistory()
            val routine = insertSampleRoutine()

            // Instancia #1 (antes de matar el proceso)
            val manager1 = createManager(backgroundScope)
            val started = manager1.startFromRoutine(routine.routine.id)!!
            val benchEx = started.exercises[0]
            val rowEx = started.exercises[1]
            val benchSetId = benchEx.sets[0].id
            val rowSetId = rowEx.sets[0].id

            // Copiamos Anterior en el primer ejercicio (85 kg x 6) y marcamos serie
            val copied = manager1.copyPreviousToSet(benchEx.workoutExercise.id, benchSetId, TrackingType.WEIGHT_REPS)
            assertEquals(85.0, copied?.weightKg ?: 0.0, 1e-6)
            assertEquals(6, copied?.reps)

            // Al ser superserie (A -> A), completar bench NO arranca descanso; completar row SÍ arranca 120 s
            manager1.toggleSetCompleted(benchEx.workoutExercise.id, benchSetId)
            assertNull(manager1.state.value.restTimer)

            manager1.updateSetValues(rowEx.workoutExercise.id, rowSetId, weightKg = 72.5, updateWeight = true)
            manager1.updateSetValues(rowEx.workoutExercise.id, rowSetId, reps = 10, updateReps = true)
            manager1.toggleSetCompleted(rowEx.workoutExercise.id, rowSetId)
            assertNotNull(manager1.state.value.restTimer)
            assertEquals(120, RestTimer.remainingSeconds(manager1.state.value.restTimer!!, clock))

            manager1.flushNow()

            // Avanzamos el reloj 45 s mientras el proceso estuvo cerrado
            clock.advanceMillis(45_000L)

            // Instancia #2 (nuevo proceso sobre la misma base Room y DataStore)
            val freshNotificationController = FakeWorkoutNotificationController()
            val manager2 =
                ActiveWorkoutManager(
                    workoutRepository = workoutRepository,
                    routineRepository = routineRepository,
                    personalRecordRepository = personalRecordRepository,
                    settingsRepository = settingsRepository,
                    activeRestTimerStore = restTimerStore,
                    notificationController = freshNotificationController,
                    clock = clock,
                    scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
                )

            manager2.restoreIfNeeded()
            val restored = manager2.state.value

            assertTrue(restored.isRestored)
            assertNotNull(restored.workout)
            assertEquals(started.workout.id, restored.workout?.workout?.id)
            assertEquals("Torso A", restored.workout?.workout?.name)
            assertEquals(2, restored.workout?.exercises?.size)

            // Serie 1 conserva datos y estado completado
            val restoredBenchSet = restored.workout?.exercises?.get(0)?.sets?.get(0)!!
            assertTrue(restoredBenchSet.completed)
            assertEquals(85.0, restoredBenchSet.weightKg ?: 0.0, 1e-6)
            assertEquals(6, restoredBenchSet.reps)

            // Placeholders de rutina reconstruidos para series restantes
            val secondBenchSetId = restored.workout.exercises[0].sets[1].id
            assertEquals(90.0, restored.targetPlaceholdersBySetId[secondBenchSetId]?.targetWeightKg ?: 0.0, 1e-6)

            // Columna "Anterior" cargada desde la última sesión completada
            val prevForBench = restored.previousSetsByWorkoutExerciseId[benchEx.workoutExercise.id]
            assertEquals(85.0, prevForBench?.get(0)?.weightKg ?: 0.0, 1e-6)

            // Temporizador de descanso restaurado con tiempo restante exacto (120 - 45 = 75 s) y alarma reprogramada
            assertNotNull(restored.restTimer)
            assertEquals(75, RestTimer.remainingSeconds(restored.restTimer!!, clock))
            assertEquals(1, freshNotificationController.scheduledAlarmsCount)
        }

    @Test
    fun `reemplazar ejercicio conserva sus series y terminar guarda en transaccion`() =
        runTest(UnconfinedTestDispatcher()) {
            seedSampleExercisesAndHistory()
            val routine = insertSampleRoutine()
            val manager = createManager(backgroundScope)

            val started = manager.startFromRoutine(routine.routine.id)!!
            val benchWeId = started.exercises[0].workoutExercise.id
            val firstSetId = started.exercises[0].sets[0].id
            val secondSetId = started.exercises[0].sets[1].id

            manager.updateSetValues(benchWeId, firstSetId, weightKg = 80.0, updateWeight = true)
            manager.updateSetValues(benchWeId, firstSetId, reps = 8, updateReps = true)
            manager.toggleSetCompleted(benchWeId, firstSetId)

            manager.updateSetValues(benchWeId, secondSetId, weightKg = 90.0, updateWeight = true)
            manager.updateSetValues(benchWeId, secondSetId, reps = 6, updateReps = true)

            // Añadir serie copia la anterior (serie 2 -> 90 kg × 6, pendiente)
            val addedSet = manager.addSet(benchWeId)
            assertNotNull(addedSet)
            assertEquals(90.0, addedSet?.weightKg ?: 0.0, 1e-6)
            assertEquals(6, addedSet?.reps)

            // Reemplazar press banca por press inclinado conservando sus 3 series (2 de rutina + 1 añadida)
            manager.replaceExercise(benchWeId, "ex-incline")
            val afterReplace = manager.state.value.workout!!.exercises[0]
            assertEquals("ex-incline", afterReplace.workoutExercise.exerciseId)
            assertEquals(3, afterReplace.sets.size)
            assertEquals(80.0, afterReplace.sets[0].weightKg ?: 0.0, 1e-6)

            // Terminar descartando series sin marcar
            clock.advanceMillis(60_000L)
            val finishedId = manager.finishWorkout(IncompleteSetsStrategy.DISCARD_INCOMPLETE)
            assertEquals(started.workout.id, finishedId)
            assertNull(manager.state.value.workout)
            assertNull(workoutRepository.getActiveWorkout())

            val savedCompleted = workoutRepository.getWorkoutWithExercises(started.workout.id)
            assertNotNull(savedCompleted)
            assertEquals(WorkoutStatus.COMPLETED, savedCompleted?.workout?.status)
            assertEquals(clock.millis(), savedCompleted?.workout?.endedAt)
            assertEquals(1, savedCompleted?.exercises?.size)
            assertEquals(1, savedCompleted?.exercises?.get(0)?.sets?.size)
            assertTrue(notificationController.stoppedWorkoutNotificationCount >= 1)

            // Al terminar un entreno se detectan y guardan automáticamente los nuevos récords en personal_records
            val savedRecords = personalRecordRepository.getRecordsForWorkout(started.workout.id)
            assertTrue(savedRecords.isNotEmpty())
            assertTrue(savedRecords.all { it.workoutSetId == firstSetId })
        }

    @Test
    fun `ActiveWorkoutViewModel onExercisesSelected añade y reemplaza ejercicios y los persiste en Room`() =
        runTest(UnconfinedTestDispatcher()) {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                seedSampleExercisesAndHistory()
                val manager = createManager(backgroundScope)
                val viewModel =
                    ActiveWorkoutViewModel(
                        initialRoutineId = null,
                        savedStateHandle = SavedStateHandle(),
                        activeWorkoutManager = manager,
                        exerciseRepository = exerciseRepository,
                        settingsRepository = settingsRepository,
                        clock = clock,
                        systemLanguageProvider = { "es" }
                    )

                viewModel.initializeIfNeeded("Entreno rápido")
                manager.state.first { it.workout != null }

                viewModel.onPrepareAddExercises()
                viewModel.onExercisesSelected(listOf("ex-bench", "ex-row"))

                val afterAdd =
                    workoutRepository.observeActiveWorkout().first { workout ->
                        workout?.exercises?.map { it.workoutExercise.exerciseId } == listOf("ex-bench", "ex-row")
                    }
                assertNotNull(afterAdd)
                assertEquals(
                    listOf("ex-bench", "ex-row"),
                    afterAdd?.exercises?.map { it.workoutExercise.exerciseId }
                )

                val firstWorkoutExerciseId = afterAdd!!.exercises.first().workoutExercise.id
                viewModel.onPrepareReplaceExercise(firstWorkoutExerciseId)
                viewModel.onExercisesSelected(listOf("ex-incline"))

                val afterReplace =
                    workoutRepository.observeActiveWorkout().first { workout ->
                        workout?.exercises?.map { it.workoutExercise.exerciseId } == listOf("ex-incline", "ex-row")
                    }
                assertEquals(
                    listOf("ex-incline", "ex-row"),
                    afterReplace?.exercises?.map { it.workoutExercise.exerciseId }
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `edicion de serie y notas persiste inmediatamente sin flushNow ni avance de reloj ante muerte del proceso`() =
        runTest {
            seedSampleExercisesAndHistory()
            val routine = insertSampleRoutine()

            val processJob = SupervisorJob()
            val processScope = CoroutineScope(processJob + StandardTestDispatcher(testScheduler))
            val manager1 = createManager(processScope)

            val started = manager1.startFromRoutine(routine.routine.id)!!
            val benchWeId = started.exercises[0].workoutExercise.id
            val benchSetId = started.exercises[0].sets[0].id

            manager1.updateSetValues(
                workoutExerciseId = benchWeId,
                setId = benchSetId,
                weightKg = 102.5,
                updateWeight = true,
                reps = 9,
                updateReps = true,
                durationS = 45,
                updateDuration = true,
                distanceM = 120.0,
                updateDistance = true
            )
            manager1.updateWorkoutName("Torso editado")
            manager1.updateWorkoutNotes("Nota entreno")
            manager1.updateExerciseNotes(benchWeId, "Nota ejercicio")

            // Ejecuta en t = 0 ms sin avanzar el reloj ni llamar a flushNow() y espera la confirmación en Room
            workoutRepository.observeActiveWorkout().first { workout ->
                val ex = workout?.exercises?.firstOrNull()
                val set = ex?.sets?.firstOrNull()
                workout?.workout?.name == "Torso editado" &&
                    workout.workout.notes == "Nota entreno" &&
                    ex?.workoutExercise?.notes == "Nota ejercicio" &&
                    set?.weightKg == 102.5 &&
                    set.reps == 9 &&
                    set.durationS == 45 &&
                    set.distanceM == 120.0
            }
            assertEquals(0L, testScheduler.currentTime)

            // Simula muerte abrupta del proceso antes de cualquier onStop()/flushNow()
            processJob.cancel()

            val manager2 = createManager(backgroundScope)
            manager2.restoreIfNeeded()
            val restored = manager2.state.value.workout
            assertNotNull(restored)
            assertEquals("Torso editado", restored?.workout?.name)
            assertEquals("Nota entreno", restored?.workout?.notes)
            assertEquals("Nota ejercicio", restored?.exercises?.get(0)?.workoutExercise?.notes)

            val restoredSet = restored?.exercises?.get(0)?.sets?.get(0)!!
            assertEquals(102.5, restoredSet.weightKg ?: 0.0, 1e-6)
            assertEquals(9, restoredSet.reps)
            assertEquals(45, restoredSet.durationS)
            assertEquals(120.0, restoredSet.distanceM ?: 0.0, 1e-6)
        }

    @Test
    fun `ediciones rapidas durante escritura en curso coalescen sin cancelar y sobreviven a muerte del proceso`() =
        runTest {
            seedSampleExercisesAndHistory()
            val routine = insertSampleRoutine()

            val gatedRepo = GatedWorkoutRepository(workoutRepository)
            val processJob = SupervisorJob()
            val processScope = CoroutineScope(processJob + StandardTestDispatcher(testScheduler))
            val manager1 = createManager(processScope, repo = gatedRepo)

            val started = manager1.startFromRoutine(routine.routine.id)!!
            val benchWeId = started.exercises[0].workoutExercise.id
            val benchSetId = started.exercises[0].sets[0].id

            gatedRepo.resetAndArmGate()
            manager1.updateSetValues(benchWeId, benchSetId, reps = 8, updateReps = true)
            gatedRepo.awaitBlockedSave()

            // Mientras la escritura #1 sigue en curso en Room, llegan múltiples ediciones seguidas + 1 no-op
            manager1.updateSetValues(benchWeId, benchSetId, reps = 9, updateReps = true)
            manager1.updateSetValues(benchWeId, benchSetId, reps = 10, updateReps = true)
            manager1.updateSetValues(benchWeId, benchSetId, weightKg = 102.5, updateWeight = true)
            manager1.updateSetValues(benchWeId, benchSetId, weightKg = 102.5, updateWeight = true)

            gatedRepo.releaseGate()
            gatedRepo.awaitSavesCompleted(2)

            // Escritura inicial #1 + 1 escritura coalescente #2 con el estado final, sin avanzar reloj
            assertEquals(2, gatedRepo.saveCount)
            assertEquals(0L, testScheduler.currentTime)

            processJob.cancel()

            val manager2 = createManager(backgroundScope)
            manager2.restoreIfNeeded()
            val restoredSet = manager2.state.value.workout!!.exercises[0].sets[0]
            assertEquals(102.5, restoredSet.weightKg ?: 0.0, 1e-6)
            assertEquals(10, restoredSet.reps)
        }

    @Test
    fun `finishWorkout durante escritura en curso espera limpiamente sin sobrescribir estado COMPLETED`() = runTest {
        seedSampleExercisesAndHistory()
        val routine = insertSampleRoutine()

        val gatedRepo = GatedWorkoutRepository(workoutRepository)
        val manager = createManager(backgroundScope, repo = gatedRepo)
        val started = manager.startFromRoutine(routine.routine.id)!!
        val benchWeId = started.exercises[0].workoutExercise.id
        val benchSetId = started.exercises[0].sets[0].id
        testScheduler.runCurrent()

        gatedRepo.resetAndArmGate()
        manager.updateSetValues(benchWeId, benchSetId, weightKg = 110.0, updateWeight = true)
        testScheduler.runCurrent()
        gatedRepo.awaitBlockedSave()

        // Llega otro cambio y justo después el usuario pulsa terminar
        manager.updateSetValues(benchWeId, benchSetId, reps = 5, updateReps = true)
        val finishDeferred = async { manager.finishWorkout(IncompleteSetsStrategy.MARK_ALL_COMPLETED) }
        testScheduler.runCurrent()

        gatedRepo.releaseGate()
        testScheduler.runCurrent()

        val finishedId = finishDeferred.await()
        assertEquals(started.workout.id, finishedId)
        assertNull(workoutRepository.getActiveWorkout())

        val persisted = workoutRepository.getWorkoutWithExercises(started.workout.id)
        assertNotNull(persisted)
        assertEquals(WorkoutStatus.COMPLETED, persisted?.workout?.status)
        val persistedSet = persisted?.exercises?.get(0)?.sets?.get(0)!!
        assertEquals(110.0, persistedSet.weightKg ?: 0.0, 1e-6)
        assertEquals(5, persistedSet.reps)
        assertTrue(persistedSet.completed)
    }

    @Test
    fun `tras muerte del proceso la alarma de descanso dispara aviso y resincroniza la notificacion`() =
        runTest(UnconfinedTestDispatcher()) {
            seedSampleExercisesAndHistory()
            val routine = insertSampleRoutine()

            val manager1 = createManager(backgroundScope)
            val started = manager1.startFromRoutine(routine.routine.id)!!
            val rowWeId = started.exercises[1].workoutExercise.id
            val rowSetId = started.exercises[1].sets[0].id
            manager1.toggleSetCompleted(rowWeId, rowSetId)
            val restEndMillis = manager1.state.value.restTimer!!.endAtMillis

            // Muere el proceso y vence el descanso antes de despertar el receptor de alarma
            clock.advanceMillis(121_000L)

            val freshController = FakeWorkoutNotificationController()
            val manager2 =
                ActiveWorkoutManager(
                    workoutRepository = workoutRepository,
                    routineRepository = routineRepository,
                    personalRecordRepository = personalRecordRepository,
                    settingsRepository = settingsRepository,
                    activeRestTimerStore = restTimerStore,
                    notificationController = freshController,
                    clock = clock,
                    scope = backgroundScope
                )

            manager2.onRestAlarmReceived(expectedEndAtMillis = restEndMillis)

            assertNotNull(manager2.state.value.workout)
            assertNull(manager2.state.value.restTimer)
            assertNull(restTimerStore.stored)
            assertEquals(1, freshController.notifyRestFinishedCount)
            assertEquals(1, freshController.syncNotificationCount)
            assertNull(freshController.lastSyncedRestTimer)
        }

    @Test
    fun `tras muerte del proceso sin descanso activo al reabrir se restaura y sincroniza la notificacion`() =
        runTest(UnconfinedTestDispatcher()) {
            seedSampleExercisesAndHistory()
            val manager1 = createManager(backgroundScope)
            manager1.startEmptyWorkout("Fuerza")

            val freshController = FakeWorkoutNotificationController()
            val manager2 =
                ActiveWorkoutManager(
                    workoutRepository = workoutRepository,
                    routineRepository = routineRepository,
                    personalRecordRepository = personalRecordRepository,
                    settingsRepository = settingsRepository,
                    activeRestTimerStore = restTimerStore,
                    notificationController = freshController,
                    clock = clock,
                    scope = backgroundScope
                )

            manager2.restoreIfNeeded()
            manager2.syncNotificationForForeground()

            assertNotNull(manager2.state.value.workout)
            assertNull(manager2.state.value.restTimer)
            assertEquals(1, freshController.syncNotificationCount)
            assertNull(freshController.lastSyncedRestTimer)
        }

    @Test
    fun `saveCompletedWorkoutWithRecords revierte toda la transaccion si falla la insercion de records`() =
        runTest(UnconfinedTestDispatcher()) {
            seedSampleExercisesAndHistory()
            val routine = insertSampleRoutine()
            val manager = createManager(backgroundScope)
            val started = manager.startFromRoutine(routine.routine.id)!!
            val benchWeId = started.exercises[0].workoutExercise.id
            val benchSetId = started.exercises[0].sets[0].id
            manager.updateSetValues(benchWeId, benchSetId, weightKg = 130.0, updateWeight = true)
            manager.toggleSetCompleted(benchWeId, benchSetId)

            val inProgressBefore = workoutRepository.getWorkoutWithExercises(started.workout.id)!!
            val invalidRecord =
                PersonalRecordEntity(
                    id = "pr-broken-fk",
                    exerciseId = "ex-bench",
                    recordType = RecordType.MAX_WEIGHT,
                    value = 130.0,
                    workoutSetId = "non-existent-set-id",
                    achievedAt = clock.millis(),
                    createdAt = clock.millis(),
                    updatedAt = clock.millis()
                )

            var caughtFailure = false
            try {
                database.workoutDao().saveCompletedWorkoutWithRecords(
                    workout =
                        inProgressBefore.workout
                            .copy(status = WorkoutStatus.COMPLETED, endedAt = clock.millis())
                            .toEntity(),
                    exercises = inProgressBefore.exercises.map { it.workoutExercise.toEntity() },
                    sets = inProgressBefore.exercises.flatMap { ex -> ex.sets.map { it.toEntity() } },
                    records = listOf(invalidRecord)
                )
            } catch (_: Throwable) {
                caughtFailure = true
            }

            assertTrue(caughtFailure)
            val reloaded = workoutRepository.getWorkoutWithExercises(started.workout.id)
            assertEquals(WorkoutStatus.IN_PROGRESS, reloaded?.workout?.status)
            assertNull(reloaded?.workout?.endedAt)
            assertTrue(personalRecordRepository.getRecordsForWorkout(started.workout.id).isEmpty())
        }

    @Test
    fun `finishWorkout sobre entreno sin ejercicios no lo guarda y limpia el estado activo`() =
        runTest(UnconfinedTestDispatcher()) {
            val manager = createManager(backgroundScope)
            val started = manager.startEmptyWorkout("Entreno libre")
            val restEndBefore = clock.millis() + 60_000L
            restTimerStore.save(
                RestTimerState(
                    workoutId = started.workout.id,
                    exerciseId = null,
                    startedAtMillis = clock.millis(),
                    endAtMillis = restEndBefore,
                    totalDurationSeconds = 60
                )
            )

            val finishedId = manager.finishWorkout(IncompleteSetsStrategy.DISCARD_INCOMPLETE)

            assertNull(finishedId)
            assertNull(manager.state.value.workout)
            assertNull(manager.state.value.restTimer)
            assertNull(restTimerStore.stored)
            assertTrue(notificationController.stoppedWorkoutNotificationCount >= 1)
            assertNull(workoutRepository.getActiveWorkout())
            assertNull(workoutRepository.getWorkoutWithExercises(started.workout.id))
            assertFalse(
                workoutRepository.observeCompletedWorkouts().first().any { it.id == started.workout.id }
            )
        }

    @Test
    fun `finishWorkout con DISCARD_INCOMPLETE y sin series completadas elimina el entreno sin guardarlo`() =
        runTest(UnconfinedTestDispatcher()) {
            seedSampleExercisesAndHistory()
            val routine = insertSampleRoutine()
            val manager = createManager(backgroundScope)
            val started = manager.startFromRoutine(routine.routine.id)
            assertNotNull(started)
            val startedWorkoutId = requireNotNull(started).workout.id

            val finishedId = manager.finishWorkout(IncompleteSetsStrategy.DISCARD_INCOMPLETE)

            assertNull(finishedId)
            assertNull(manager.state.value.workout)
            assertNull(workoutRepository.getActiveWorkout())
            assertNull(workoutRepository.getWorkoutWithExercises(startedWorkoutId))
            assertTrue(personalRecordRepository.getRecordsForWorkout(startedWorkoutId).isEmpty())
            assertFalse(
                workoutRepository.observeCompletedWorkouts().first().any { it.id == startedWorkoutId }
            )
        }

    @Test
    fun `ActiveWorkoutViewModel al terminar entreno sin ejercicios navega hacia atras sin guardarlo`() =
        runTest(UnconfinedTestDispatcher()) {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                seedSampleExercisesAndHistory()
                val manager = createManager(backgroundScope)
                val viewModel =
                    ActiveWorkoutViewModel(
                        initialRoutineId = null,
                        savedStateHandle = SavedStateHandle(),
                        activeWorkoutManager = manager,
                        exerciseRepository = exerciseRepository,
                        settingsRepository = settingsRepository,
                        clock = clock,
                        systemLanguageProvider = { "es" }
                    )

                viewModel.uiState.test {
                    viewModel.initializeIfNeeded("Entreno libre")
                    var activeState = awaitItem()
                    while (!activeState.hasActiveWorkout) {
                        activeState = awaitItem()
                    }
                    val startedWorkoutId = requireNotNull(activeState.workoutId)

                    viewModel.onRequestFinishWorkout()

                    var discardedState = awaitItem()
                    while (!discardedState.shouldNavigateBackAfterDiscard || discardedState.hasActiveWorkout) {
                        discardedState = awaitItem()
                    }
                    assertNull(discardedState.completedWorkoutIdForSummary)
                    assertFalse(discardedState.hasActiveWorkout)
                    assertNull(workoutRepository.getActiveWorkout())
                    assertNull(workoutRepository.getWorkoutWithExercises(startedWorkoutId))
                    assertFalse(
                        workoutRepository.observeCompletedWorkouts().first().any { it.id == startedWorkoutId }
                    )

                    cancelAndIgnoreRemainingEvents()
                }
            } finally {
                Dispatchers.resetMain()
            }
        }

    private fun createManager(
        scope: CoroutineScope,
        repo: WorkoutRepository = workoutRepository
    ): ActiveWorkoutManager = ActiveWorkoutManager(
        workoutRepository = repo,
        routineRepository = routineRepository,
        personalRecordRepository = personalRecordRepository,
        settingsRepository = settingsRepository,
        activeRestTimerStore = restTimerStore,
        notificationController = notificationController,
        clock = clock,
        scope = scope
    )

    private suspend fun seedSampleExercisesAndHistory() {
        database.exerciseDao().upsertAll(
            listOf(
                ExerciseDaoTest.sampleExercise(id = "ex-bench", nameEs = "Press banca", nameEn = "Bench press"),
                ExerciseDaoTest.sampleExercise(id = "ex-row", nameEs = "Remo", nameEn = "Barbell row"),
                ExerciseDaoTest.sampleExercise(
                    id = "ex-incline",
                    nameEs = "Press inclinado",
                    nameEn = "Incline press"
                )
            )
        )

        // Sesión completada previa para probar "Anterior"
        workoutRepository.saveWorkoutWithExercises(
            WorkoutWithExercises(
                workout =
                    Workout(
                        id = "w-prev",
                        name = "Torso previo",
                        routineId = null,
                        startedAt = 10_000L,
                        endedAt = 13_000L,
                        notes = "",
                        status = WorkoutStatus.COMPLETED,
                        createdAt = 10_000L,
                        updatedAt = 13_000L
                    ),
                exercises =
                    listOf(
                        WorkoutExerciseWithSets(
                            workoutExercise =
                                WorkoutExercise(
                                    id = "we-prev-bench",
                                    workoutId = "w-prev",
                                    exerciseId = "ex-bench",
                                    position = 0,
                                    supersetGroup = null,
                                    restSeconds = 90,
                                    notes = "",
                                    createdAt = 10_000L,
                                    updatedAt = 10_000L
                                ),
                            sets =
                                listOf(
                                    WorkoutSet(
                                        id = "ws-prev-1",
                                        workoutExerciseId = "we-prev-bench",
                                        position = 0,
                                        setType = SetType.NORMAL,
                                        weightKg = 85.0,
                                        reps = 6,
                                        rpe = 8.0,
                                        durationS = null,
                                        distanceM = null,
                                        completed = true,
                                        completedAt = 11_000L,
                                        createdAt = 10_000L,
                                        updatedAt = 11_000L
                                    )
                                )
                        )
                    )
            )
        )
    }

    private suspend fun insertSampleRoutine(): RoutineWithExercises {
        val routine =
            RoutineWithExercises(
                routine =
                    Routine(
                        id = "r-torso",
                        folderId = null,
                        name = "Torso A",
                        notes = "Controlar bajada",
                        position = 0,
                        createdAt = 5_000L,
                        updatedAt = 5_000L
                    ),
                exercises =
                    listOf(
                        RoutineExerciseWithSets(
                            routineExercise =
                                RoutineExercise(
                                    id = "re-bench",
                                    routineId = "r-torso",
                                    exerciseId = "ex-bench",
                                    position = 0,
                                    supersetGroup = "A",
                                    restSeconds = 90,
                                    notes = "Pausa",
                                    createdAt = 5_000L,
                                    updatedAt = 5_000L
                                ),
                            sets =
                                listOf(
                                    RoutineSet(
                                        id = "rs-b1",
                                        routineExerciseId = "re-bench",
                                        position = 0,
                                        setType = SetType.NORMAL,
                                        targetWeightKg = 85.0,
                                        targetRepsMin = 6,
                                        targetRepsMax = 8,
                                        targetDurationS = null,
                                        targetDistanceM = null,
                                        createdAt = 5_000L,
                                        updatedAt = 5_000L
                                    ),
                                    RoutineSet(
                                        id = "rs-b2",
                                        routineExerciseId = "re-bench",
                                        position = 1,
                                        setType = SetType.NORMAL,
                                        targetWeightKg = 90.0,
                                        targetRepsMin = 5,
                                        targetRepsMax = 6,
                                        targetDurationS = null,
                                        targetDistanceM = null,
                                        createdAt = 5_000L,
                                        updatedAt = 5_000L
                                    )
                                )
                        ),
                        RoutineExerciseWithSets(
                            routineExercise =
                                RoutineExercise(
                                    id = "re-row",
                                    routineId = "r-torso",
                                    exerciseId = "ex-row",
                                    position = 1,
                                    supersetGroup = "A",
                                    restSeconds = 120,
                                    notes = "",
                                    createdAt = 5_000L,
                                    updatedAt = 5_000L
                                ),
                            sets =
                                listOf(
                                    RoutineSet(
                                        id = "rs-r1",
                                        routineExerciseId = "re-row",
                                        position = 0,
                                        setType = SetType.NORMAL,
                                        targetWeightKg = 70.0,
                                        targetRepsMin = 10,
                                        targetRepsMax = 10,
                                        targetDurationS = null,
                                        targetDistanceM = null,
                                        createdAt = 5_000L,
                                        updatedAt = 5_000L
                                    )
                                )
                        )
                    )
            )
        routineRepository.saveRoutineWithExercises(routine)
        return routine
    }

    private class MutableFakeClock(initialMillis: Long) : Clock() {
        private var currentMillis: Long = initialMillis

        fun advanceMillis(deltaMillis: Long) {
            currentMillis += deltaMillis
        }

        override fun getZone(): ZoneId = ZoneOffset.UTC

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

    private class FakeActiveRestTimerStore : ActiveRestTimerStore {
        var stored: RestTimerState? = null

        override suspend fun load(): RestTimerState? = stored

        override suspend fun save(state: RestTimerState?) {
            stored = state
        }
    }

    private class FakeWorkoutNotificationController : WorkoutNotificationController {
        var scheduledAlarmsCount = 0
        var stoppedWorkoutNotificationCount = 0
        var syncNotificationCount = 0
        var notifyRestFinishedCount = 0
        var lastSyncedRestTimer: RestTimerState? = null

        override fun syncWorkoutNotification(workout: WorkoutWithExercises, restTimer: RestTimerState?) {
            syncNotificationCount += 1
            lastSyncedRestTimer = restTimer
        }

        override fun stopWorkoutNotification() {
            stoppedWorkoutNotificationCount += 1
        }

        override fun scheduleRestAlarm(workoutId: String, workoutName: String, endAtMillis: Long) {
            scheduledAlarmsCount += 1
        }

        override fun cancelRestAlarm() = Unit

        override fun notifyRestFinished(workoutName: String, settings: Settings, isWorkoutScreenVisible: Boolean) {
            notifyRestFinishedCount += 1
        }

        override fun cancelRestFinishedNotification() = Unit

        override fun canScheduleExactAlarms(): Boolean = true
    }

    private class GatedWorkoutRepository(private val delegate: WorkoutRepository) : WorkoutRepository by delegate {
        var saveCount: Int = 0
            private set

        private val completedSaves = MutableStateFlow(0)
        private var nextSaveGate: CompletableDeferred<Unit>? = null
        private var blockedSignal: CompletableDeferred<Unit>? = null

        fun resetAndArmGate() {
            saveCount = 0
            completedSaves.value = 0
            nextSaveGate = CompletableDeferred()
            blockedSignal = CompletableDeferred()
        }

        suspend fun awaitBlockedSave() {
            blockedSignal?.await()
        }

        fun releaseGate() {
            nextSaveGate?.complete(Unit)
            nextSaveGate = null
        }

        suspend fun awaitSavesCompleted(count: Int) {
            completedSaves.first { it >= count }
        }

        override suspend fun saveWorkoutWithExercises(workoutWithExercises: WorkoutWithExercises) {
            val invocationIndex = ++saveCount
            val gate = nextSaveGate
            if (gate != null && invocationIndex == 1) {
                blockedSignal?.complete(Unit)
                gate.await()
            }
            delegate.saveWorkoutWithExercises(workoutWithExercises)
            completedSaves.value = completedSaves.value + 1
        }
    }
}
