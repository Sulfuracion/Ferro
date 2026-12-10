package com.davidguijo.ferro.feature.progress

import app.cash.turbine.test
import com.davidguijo.ferro.core.data.local.FerroDatabase
import com.davidguijo.ferro.core.data.local.createInMemoryFerroDatabase
import com.davidguijo.ferro.core.data.repository.RoomExerciseRepository
import com.davidguijo.ferro.core.data.repository.RoomPersonalRecordRepository
import com.davidguijo.ferro.core.data.repository.RoomWorkoutRepository
import com.davidguijo.ferro.core.domain.WeightUnit
import com.davidguijo.ferro.core.domain.model.AppLanguage
import com.davidguijo.ferro.core.domain.model.BodyMeasurement
import com.davidguijo.ferro.core.domain.model.Equipment
import com.davidguijo.ferro.core.domain.model.Exercise
import com.davidguijo.ferro.core.domain.model.ExerciseBestValue
import com.davidguijo.ferro.core.domain.model.ExerciseChartMetric
import com.davidguijo.ferro.core.domain.model.Muscle
import com.davidguijo.ferro.core.domain.model.ProgressPhoto
import com.davidguijo.ferro.core.domain.model.ProgressTimeRange
import com.davidguijo.ferro.core.domain.model.RecordType
import com.davidguijo.ferro.core.domain.model.RecoveryStatus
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
import com.davidguijo.ferro.core.domain.repository.BodyMeasurementRepository
import com.davidguijo.ferro.core.domain.repository.SettingsRepository
import com.davidguijo.ferro.feature.exercises.ExerciseDetailViewModel
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ProgressStatsDaoAndViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private val utc = ZoneOffset.UTC
    private val nowMillis = LocalDate.of(2026, 11, 21).atTime(18, 0).toInstant(utc).toEpochMilli()
    private val fixedClock = Clock.fixed(Instant.ofEpochMilli(nowMillis), utc)

    private lateinit var database: FerroDatabase
    private lateinit var exerciseRepository: RoomExerciseRepository
    private lateinit var workoutRepository: RoomWorkoutRepository
    private lateinit var personalRecordRepository: RoomPersonalRecordRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        database = createInMemoryFerroDatabase()
        exerciseRepository = RoomExerciseRepository(database.exerciseDao(), fixedClock)
        workoutRepository = RoomWorkoutRepository(database.workoutDao(), fixedClock)
        personalRecordRepository =
            RoomPersonalRecordRepository(
                personalRecordDao = database.personalRecordDao(),
                workoutDao = database.workoutDao(),
                exerciseDao = database.exerciseDao(),
                clock = fixedClock
            )
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `ExerciseDetailViewModel expone graficas por rango y metrica, historial, records y tabla 1 a 12 reps`() =
        runTest {
            val bench =
                Exercise(
                    id = "ex-bench",
                    nameEs = "Press banca",
                    nameEn = "Bench press",
                    primaryMuscle = Muscle.CHEST,
                    secondaryMuscles = listOf(Muscle.TRICEPS, Muscle.SHOULDERS),
                    equipment = Equipment.BARBELL,
                    trackingType = TrackingType.WEIGHT_REPS,
                    instructionsEs = "",
                    instructionsEn = "",
                    isCustom = false,
                    archived = false,
                    createdAt = 1_000L,
                    updatedAt = 1_000L
                )
            exerciseRepository.upsertExercise(bench)

            // Sesión antigua (hace 5 meses -> fuera de 3 meses, dentro de 1 año / Todo)
            val oldStart = LocalDate.of(2026, 6, 10).atTime(10, 0).toInstant(utc).toEpochMilli()
            val oldWorkout =
                completedWorkout(
                    id = "w-old",
                    name = "Torso antiguo",
                    startedAt = oldStart,
                    endedAt = oldStart + 45 * 60_000L,
                    exerciseId = "ex-bench",
                    sets =
                        listOf(
                            completedSet("s-old-warm", "we-w-old", 0, SetType.WARMUP, 60.0, 10, oldStart + 60_000L),
                            completedSet("s-old-1", "we-w-old", 1, SetType.NORMAL, 80.0, 5, oldStart + 120_000L)
                        )
                )

            // Sesión reciente (hace 2 días)
            val recentStart = LocalDate.of(2026, 11, 19).atTime(10, 0).toInstant(utc).toEpochMilli()
            val recentWorkout =
                completedWorkout(
                    id = "w-recent",
                    name = "Torso reciente",
                    startedAt = recentStart,
                    endedAt = recentStart + 60 * 60_000L,
                    exerciseId = "ex-bench",
                    sets =
                        listOf(
                            completedSet("s-rec-1", "we-w-recent", 0, SetType.NORMAL, 100.0, 5, recentStart + 60_000L),
                            completedSet("s-rec-2", "we-w-recent", 1, SetType.NORMAL, 110.0, 1, recentStart + 180_000L)
                        )
                )

            workoutRepository.saveWorkoutWithExercises(oldWorkout)
            personalRecordRepository.evaluateAndSaveRecordsForCompletedWorkout(oldWorkout)
            workoutRepository.saveWorkoutWithExercises(recentWorkout)
            personalRecordRepository.evaluateAndSaveRecordsForCompletedWorkout(recentWorkout)

            val settingsRepo = FakeSettingsRepository(Settings(weightUnit = WeightUnit.KG))
            val viewModel =
                ExerciseDetailViewModel(
                    exerciseId = "ex-bench",
                    exerciseRepository = exerciseRepository,
                    workoutRepository = workoutRepository,
                    personalRecordRepository = personalRecordRepository,
                    settingsRepository = settingsRepo,
                    clock = fixedClock,
                    zoneId = utc,
                    systemLanguageProvider = { "es" }
                )

            viewModel.uiState.test {
                var state3m = awaitItem()
                while (!state3m.isLoaded) {
                    state3m = awaitItem()
                }
                // En 3 meses solo aparece la sesión reciente (< 2 puntos -> estado vacío en gráfica)
                assertEquals(1, state3m.chartPoints.size)
                assertFalse(state3m.hasEnoughChartPoints)
                assertEquals("w-recent", state3m.chartPoints.first().workoutId)
                // 100 * (1 + 5/30) = 116.6667 > 110 (1 rep)
                assertEquals(100.0 * (1.0 + 5.0 / 30.0), state3m.chartPoints.first().valueKg, 1e-3)
                assertEquals(2, state3m.historyEntries.size)
                assertEquals(110.0, state3m.repMaxTable.getValue(1).weightKg, 1e-4)
                assertEquals(100.0, state3m.repMaxTable.getValue(5).weightKg, 1e-4)
                assertTrue(state3m.bestRecords.any { it.record.recordType == RecordType.MAX_WEIGHT })

                // Cambiar a rango ALL incluye ambas sesiones en orden cronológico (>= 2 puntos -> muestra gráfica)
                viewModel.onSelectRange(ProgressTimeRange.ALL)
                var stateAll = awaitItem()
                while (stateAll.selectedRange != ProgressTimeRange.ALL || stateAll.chartPoints.size < 2) {
                    stateAll = awaitItem()
                }
                assertTrue(stateAll.hasEnoughChartPoints)
                assertEquals(listOf("w-old", "w-recent"), stateAll.chartPoints.map { it.workoutId })

                // Cambiar métrica a SESSION_VOLUME (ignora calentamiento)
                viewModel.onSelectMetric(ExerciseChartMetric.SESSION_VOLUME)
                var stateVol = awaitItem()
                while (stateVol.selectedMetric != ExerciseChartMetric.SESSION_VOLUME) {
                    stateVol = awaitItem()
                }
                assertEquals(listOf(400.0, 610.0), stateVol.chartPoints.map { it.valueKg })

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `ProgressViewModel agrega volumen semanal, series por grupo muscular y recuperacion desde SQL`() = runTest {
        val bench =
            Exercise(
                id = "ex-bench",
                nameEs = "Press banca",
                nameEn = "Bench press",
                primaryMuscle = Muscle.CHEST,
                secondaryMuscles = listOf(Muscle.TRICEPS),
                equipment = Equipment.BARBELL,
                trackingType = TrackingType.WEIGHT_REPS,
                instructionsEs = "",
                instructionsEn = "",
                isCustom = false,
                archived = false,
                createdAt = 1_000L,
                updatedAt = 1_000L
            )
        exerciseRepository.upsertExercise(bench)

        // Esta semana (hace 24h): 2 series efectivas + 1 calentamiento (debe excluirse)
        val thisWeekStart = nowMillis - 24 * 3_600_000L
        val w1 =
            completedWorkout(
                id = "w-this-week",
                name = "Empuje",
                startedAt = thisWeekStart,
                endedAt = thisWeekStart + 50 * 60_000L,
                exerciseId = "ex-bench",
                sets =
                    listOf(
                        completedSet("s-w", "we-w-this-week", 0, SetType.WARMUP, 40.0, 10, thisWeekStart + 60_000L),
                        completedSet("s-1", "we-w-this-week", 1, SetType.NORMAL, 100.0, 5, thisWeekStart + 120_000L),
                        completedSet("s-2", "we-w-this-week", 2, SetType.NORMAL, 100.0, 5, thisWeekStart + 180_000L)
                    )
            )

        // Semana pasada: 4 series efectivas
        val prevWeekStart = LocalDate.of(2026, 11, 11).atTime(10, 0).toInstant(utc).toEpochMilli()
        val w2 =
            completedWorkout(
                id = "w-prev-week",
                name = "Empuje previo",
                startedAt = prevWeekStart,
                endedAt = prevWeekStart + 70 * 60_000L,
                exerciseId = "ex-bench",
                sets =
                    listOf(
                        completedSet("s-p1", "we-w-prev-week", 0, SetType.NORMAL, 90.0, 5, prevWeekStart + 60_000L),
                        completedSet("s-p2", "we-w-prev-week", 1, SetType.NORMAL, 90.0, 5, prevWeekStart + 120_000L),
                        completedSet("s-p3", "we-w-prev-week", 2, SetType.NORMAL, 90.0, 5, prevWeekStart + 180_000L),
                        completedSet("s-p4", "we-w-prev-week", 3, SetType.NORMAL, 90.0, 5, prevWeekStart + 240_000L)
                    )
            )

        workoutRepository.saveWorkoutWithExercises(w1)
        workoutRepository.saveWorkoutWithExercises(w2)

        val settingsRepo = FakeSettingsRepository(Settings(firstDayOfWeek = DayOfWeek.MONDAY))
        val viewModel =
            ProgressViewModel(
                workoutRepository = workoutRepository,
                settingsRepository = settingsRepo,
                clock = fixedClock,
                zoneId = utc
            )

        viewModel.uiState.test {
            var state = awaitItem()
            while (!state.isLoaded) {
                state = awaitItem()
            }
            assertTrue(state.isLoaded)
            assertTrue(state.hasAnyData)
            assertTrue(state.hasWeeklyVolumeData)
            assertEquals(2, state.weeklyVolume.size)
            assertEquals(1_800.0, state.weeklyVolume[0].volumeKg, 1e-4)
            assertEquals(1_000.0, state.weeklyVolume[1].volumeKg, 1e-4)
            assertEquals(1, state.summaryStats.workoutsThisWeek)
            assertEquals(2.0 / 12.0, state.summaryStats.avgWorkoutsPerWeek, 1e-4)
            assertEquals(60, state.summaryStats.avgDurationMinutes)

            val byMuscle = state.muscleVolumeComparison.associateBy { it.muscle }
            assertEquals(2.0, byMuscle.getValue(Muscle.CHEST).thisWeekSets, 1e-4)
            assertEquals(1.0, byMuscle.getValue(Muscle.CHEST).previous4WeeksAvgSets, 1e-4)
            assertEquals(1.0, byMuscle.getValue(Muscle.TRICEPS).thisWeekSets, 1e-4)
            assertEquals(0.5, byMuscle.getValue(Muscle.TRICEPS).previous4WeeksAvgSets, 1e-4)

            val recoveryByMuscle = state.muscleRecovery.associateBy { it.muscle }
            assertEquals(RecoveryStatus.RECENT, recoveryByMuscle.getValue(Muscle.CHEST).status)
            assertEquals(RecoveryStatus.RECENT, recoveryByMuscle.getValue(Muscle.TRICEPS).status)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ProgressViewModel recalcula semana y recuperacion al cruzar medianoche y al reanudar`() = runTest {
        val localDispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(localDispatcher)
        val localDb = createInMemoryFerroDatabase(localDispatcher)
        try {
            val localExerciseRepo = RoomExerciseRepository(localDb.exerciseDao(), fixedClock)
            val localWorkoutRepo = RoomWorkoutRepository(localDb.workoutDao(), fixedClock)
            val bench =
                Exercise(
                    id = "ex-bench-m4",
                    nameEs = "Press banca",
                    nameEn = "Bench press",
                    primaryMuscle = Muscle.CHEST,
                    secondaryMuscles = emptyList(),
                    equipment = Equipment.BARBELL,
                    trackingType = TrackingType.WEIGHT_REPS,
                    instructionsEs = "",
                    instructionsEn = "",
                    isCustom = false,
                    archived = false,
                    createdAt = 1_000L,
                    updatedAt = 1_000L
                )
            localExerciseRepo.upsertExercise(bench)

            val saturdayMorning = LocalDateTime.of(2026, 11, 21, 10, 0, 0).toInstant(utc).toEpochMilli()
            localWorkoutRepo.saveWorkoutWithExercises(
                completedWorkout(
                    id = "w-sat-m4",
                    name = "Sábado",
                    startedAt = saturdayMorning,
                    endedAt = saturdayMorning + 3_600_000L,
                    exerciseId = "ex-bench-m4",
                    sets = listOf(completedSet("s-sat", "we-w-sat-m4", 0, SetType.NORMAL, 100.0, 5, saturdayMorning))
                )
            )

            val sundayBeforeMidnight = LocalDateTime.of(2026, 11, 22, 23, 59, 59).toInstant(utc).toEpochMilli()
            val mondayAfterMidnight = LocalDateTime.of(2026, 11, 23, 0, 0, 1).toInstant(utc).toEpochMilli()
            val tuesdayMorning = LocalDateTime.of(2026, 11, 24, 9, 0, 0).toInstant(utc).toEpochMilli()
            val mutableClock = MutableProgressClock(sundayBeforeMidnight, utc)
            val settingsRepo = FakeSettingsRepository(Settings(firstDayOfWeek = DayOfWeek.MONDAY))

            val viewModel =
                ProgressViewModel(
                    workoutRepository = localWorkoutRepo,
                    settingsRepository = settingsRepo,
                    clock = mutableClock,
                    zoneId = utc
                )

            viewModel.uiState.test {
                var initial = awaitItem()
                while (!initial.isLoaded) {
                    initial = awaitItem()
                }
                assertEquals(1, initial.summaryStats.workoutsThisWeek)
                assertEquals(1, initial.weeklyVolume.size)
                assertEquals(1, initial.muscleRecovery.single().daysSinceLastTrained)

                // Al cruzar la medianoche del domingo al lunes empieza una nueva semana
                mutableClock.setMillis(mondayAfterMidnight)
                testScheduler.advanceTimeBy(1_000L)
                testScheduler.runCurrent()

                var mondayState = awaitItem()
                while (mondayState.summaryStats.workoutsThisWeek != 0) {
                    mondayState = awaitItem()
                }
                assertEquals(0, mondayState.summaryStats.workoutsThisWeek)
                assertEquals(2, mondayState.weeklyVolume.size)
                assertEquals(0.0, mondayState.weeklyVolume.last().volumeKg, 1e-4)
                assertEquals(2, mondayState.muscleRecovery.single().daysSinceLastTrained)
                assertEquals(2, mondayState.exercises.single().daysSinceLastTrained)

                // Al reanudar la pantalla en un nuevo día sin esperar a medianoche, refreshForCurrentDate() actualiza
                mutableClock.setMillis(tuesdayMorning)
                viewModel.refreshForCurrentDate()

                var tuesdayState = awaitItem()
                while (tuesdayState.muscleRecovery.single().daysSinceLastTrained != 3) {
                    tuesdayState = awaitItem()
                }
                assertEquals(3, tuesdayState.muscleRecovery.single().daysSinceLastTrained)
                assertEquals(3, tuesdayState.exercises.single().daysSinceLastTrained)

                cancelAndIgnoreRemainingEvents()
            }
        } finally {
            localDb.close()
            Dispatchers.setMain(testDispatcher)
        }
    }

    @Test
    fun `ProgressViewModel recorta semanas vacias iniciales pero mantiene huecos intermedios y estado vacio`() =
        runTest {
            val bench =
                Exercise(
                    id = "ex-bench-gap",
                    nameEs = "Press banca",
                    nameEn = "Bench press",
                    primaryMuscle = Muscle.CHEST,
                    secondaryMuscles = emptyList(),
                    equipment = Equipment.BARBELL,
                    trackingType = TrackingType.WEIGHT_REPS,
                    instructionsEs = "",
                    instructionsEn = "",
                    isCustom = false,
                    archived = false,
                    createdAt = 1_000L,
                    updatedAt = 1_000L
                )
            exerciseRepository.upsertExercise(bench)

            val settingsRepo = FakeSettingsRepository(Settings(firstDayOfWeek = DayOfWeek.MONDAY))
            val viewModel =
                ProgressViewModel(
                    workoutRepository = workoutRepository,
                    settingsRepository = settingsRepo,
                    clock = fixedClock,
                    zoneId = utc
                )

            viewModel.uiState.test {
                var emptyState = awaitItem()
                while (!emptyState.isLoaded) {
                    emptyState = awaitItem()
                }
                assertFalse(emptyState.hasAnyData)
                assertFalse(emptyState.hasWeeklyVolumeData)
                assertTrue(emptyState.weeklyVolume.isEmpty())

                // Entreno solo hace 2 semanas (sin entrenos la semana pasada ni esta):
                // el gráfico debe mostrar 3 semanas [hace2, hace1=0, actual=0], sin 9 semanas vacías previas
                val twoWeeksAgo = LocalDate.of(2026, 11, 4).atTime(10, 0).toInstant(utc).toEpochMilli()
                workoutRepository.saveWorkoutWithExercises(
                    completedWorkout(
                        id = "w-gap-start",
                        name = "Empuje",
                        startedAt = twoWeeksAgo,
                        endedAt = twoWeeksAgo + 45 * 60_000L,
                        exerciseId = "ex-bench-gap",
                        sets =
                            listOf(
                                completedSet(
                                    id = "s-gap-1",
                                    workoutExerciseId = "we-w-gap-start",
                                    position = 0,
                                    setType = SetType.NORMAL,
                                    weightKg = 100.0,
                                    reps = 5,
                                    completedAt = twoWeeksAgo + 60_000L
                                )
                            )
                    )
                )

                var populatedState = awaitItem()
                while (!populatedState.hasWeeklyVolumeData) {
                    populatedState = awaitItem()
                }
                assertTrue(populatedState.hasAnyData)
                assertEquals(3, populatedState.weeklyVolume.size)
                assertEquals(LocalDate.of(2026, 11, 2), populatedState.weeklyVolume[0].weekStart)
                assertEquals(500.0, populatedState.weeklyVolume[0].volumeKg, 1e-4)
                assertEquals(0.0, populatedState.weeklyVolume[1].volumeKg, 1e-4)
                assertEquals(0.0, populatedState.weeklyVolume[2].volumeKg, 1e-4)
                assertEquals(1.0 / 12.0, populatedState.summaryStats.avgWorkoutsPerWeek, 1e-4)

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `ProgressViewModel gestiona lista vacia con solo WARMUP, busqueda normalizada y evento de navegacion`() =
        runTest {
            val bench =
                Exercise(
                    id = "ex-bench",
                    nameEs = "Press banca con barra",
                    nameEn = "Barbell bench press",
                    primaryMuscle = Muscle.CHEST,
                    secondaryMuscles = listOf(Muscle.TRICEPS),
                    equipment = Equipment.BARBELL,
                    trackingType = TrackingType.WEIGHT_REPS,
                    instructionsEs = "",
                    instructionsEn = "",
                    isCustom = false,
                    archived = false,
                    createdAt = 1_000L,
                    updatedAt = 1_000L
                )
            val pullup =
                Exercise(
                    id = "ex-pullup",
                    nameEs = "Dominadas pronas",
                    nameEn = "Pull-ups",
                    primaryMuscle = Muscle.LATS,
                    secondaryMuscles = listOf(Muscle.BICEPS),
                    equipment = Equipment.PULL_UP_BAR,
                    trackingType = TrackingType.BODYWEIGHT_REPS,
                    instructionsEs = "",
                    instructionsEn = "",
                    isCustom = false,
                    archived = false,
                    createdAt = 1_000L,
                    updatedAt = 1_000L
                )
            exerciseRepository.upsertExercise(bench)
            exerciseRepository.upsertExercise(pullup)

            // Entreno solo con serie de calentamiento: no debe aparecer en Ejercicios
            val warmupStart = nowMillis - 72 * 3_600_000L
            workoutRepository.saveWorkoutWithExercises(
                completedWorkout(
                    id = "w-warmup-only",
                    name = "Solo calentamiento",
                    startedAt = warmupStart,
                    endedAt = warmupStart + 15 * 60_000L,
                    exerciseId = "ex-bench",
                    sets =
                        listOf(
                            completedSet(
                                id = "s-warm-only",
                                workoutExerciseId = "we-w-warmup-only",
                                position = 0,
                                setType = SetType.WARMUP,
                                weightKg = 40.0,
                                reps = 10,
                                completedAt = warmupStart
                            )
                        )
                )
            )

            val settingsRepo = FakeSettingsRepository(Settings(language = AppLanguage.ES))
            val viewModel =
                ProgressViewModel(
                    workoutRepository = workoutRepository,
                    settingsRepository = settingsRepo,
                    clock = fixedClock,
                    zoneId = utc,
                    systemLanguageProvider = { "es" }
                )

            viewModel.uiState.test {
                var emptyState = awaitItem()
                while (!emptyState.isLoaded) {
                    emptyState = awaitItem()
                }
                assertEquals(0, emptyState.totalExercisesCount)
                assertTrue(emptyState.exercises.isEmpty())

                // Añadimos series completadas reales: bench más reciente que pullup
                val pullupStart = nowMillis - 48 * 3_600_000L
                workoutRepository.saveWorkoutWithExercises(
                    completedWorkout(
                        id = "w-pullup",
                        name = "Tirón",
                        startedAt = pullupStart,
                        endedAt = pullupStart + 30 * 60_000L,
                        exerciseId = "ex-pullup",
                        sets = listOf(completedSet("s-pu-1", "we-w-pullup", 0, SetType.NORMAL, 0.0, 12, pullupStart))
                    )
                )
                val benchStart = nowMillis - 2 * 3_600_000L
                workoutRepository.saveWorkoutWithExercises(
                    completedWorkout(
                        id = "w-bench",
                        name = "Empuje",
                        startedAt = benchStart,
                        endedAt = benchStart + 40 * 60_000L,
                        exerciseId = "ex-bench",
                        sets = listOf(completedSet("s-bn-1", "we-w-bench", 0, SetType.NORMAL, 100.0, 5, benchStart))
                    )
                )

                var populated = awaitItem()
                while (populated.totalExercisesCount < 2) {
                    populated = awaitItem()
                }
                assertEquals(listOf("ex-bench", "ex-pullup"), populated.exercises.map { it.exerciseId })
                assertEquals(ExerciseBestValue.MaxReps(12), populated.exercises[1].bestValue)

                // Búsqueda normalizada con mayúsculas y tilde
                viewModel.onExerciseQueryChanged("  PRÉSS ")
                var filtered = awaitItem()
                while (filtered.exerciseQuery != "  PRÉSS ") {
                    filtered = awaitItem()
                }
                assertEquals(listOf("ex-bench"), filtered.exercises.map { it.exerciseId })
                assertEquals(2, filtered.totalExercisesCount)

                // Búsqueda sin coincidencias deja lista vacía pero mantiene totalExercisesCount
                viewModel.onExerciseQueryChanged("sentadilla")
                var noMatches = awaitItem()
                while (noMatches.exerciseQuery != "sentadilla") {
                    noMatches = awaitItem()
                }
                assertTrue(noMatches.exercises.isEmpty())
                assertEquals(2, noMatches.totalExercisesCount)

                // Limpiar búsqueda restaura la lista ordenada
                viewModel.onExerciseQueryChanged("")
                var restored = awaitItem()
                while (restored.exerciseQuery.isNotEmpty()) {
                    restored = awaitItem()
                }
                assertEquals(listOf("ex-bench", "ex-pullup"), restored.exercises.map { it.exerciseId })

                cancelAndIgnoreRemainingEvents()
            }

            viewModel.navigationEvents.test {
                viewModel.onExerciseClick("ex-bench")
                assertEquals(ProgressNavigationEvent.OpenExerciseDetail("ex-bench"), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `ExerciseDetailViewModel calcula volumen de peso corporal lastrado y asistido segun peso corporal`() = runTest {
        val weightedDips =
            Exercise(
                id = "ex-weighted-dips",
                nameEs = "Fondos lastrados",
                nameEn = "Weighted dips",
                primaryMuscle = Muscle.CHEST,
                secondaryMuscles = listOf(Muscle.TRICEPS),
                equipment = Equipment.BODYWEIGHT,
                trackingType = TrackingType.WEIGHTED_BODYWEIGHT,
                instructionsEs = "",
                instructionsEn = "",
                isCustom = false,
                archived = false,
                createdAt = 1_000L,
                updatedAt = 1_000L
            )
        exerciseRepository.upsertExercise(weightedDips)

        val s1 = nowMillis - 7 * 24 * 3_600_000L
        val s2 = nowMillis - 2 * 24 * 3_600_000L
        workoutRepository.saveWorkoutWithExercises(
            completedWorkout(
                id = "w-dips-1",
                name = "Empuje 1",
                startedAt = s1,
                endedAt = s1 + 30 * 60_000L,
                exerciseId = "ex-weighted-dips",
                sets = listOf(completedSet("s-d1", "we-w-dips-1", 0, SetType.NORMAL, 10.0, 10, s1))
            )
        )
        workoutRepository.saveWorkoutWithExercises(
            completedWorkout(
                id = "w-dips-2",
                name = "Empuje 2",
                startedAt = s2,
                endedAt = s2 + 30 * 60_000L,
                exerciseId = "ex-weighted-dips",
                sets = listOf(completedSet("s-d2", "we-w-dips-2", 0, SetType.NORMAL, 20.0, 8, s2))
            )
        )

        val bodyWeightKg = 80.0
        val viewModel =
            ExerciseDetailViewModel(
                exerciseId = "ex-weighted-dips",
                exerciseRepository = exerciseRepository,
                workoutRepository = workoutRepository,
                personalRecordRepository = personalRecordRepository,
                settingsRepository = FakeSettingsRepository(Settings()),
                clock = fixedClock,
                zoneId = utc,
                systemLanguageProvider = { "es" },
                bodyMeasurementRepository = FakeBodyMeasurementRepository(bodyWeightKg)
            )

        viewModel.uiState.test {
            viewModel.onSelectMetric(ExerciseChartMetric.SESSION_VOLUME)
            var state = awaitItem()
            while (!state.isLoaded ||
                state.selectedMetric != ExerciseChartMetric.SESSION_VOLUME ||
                state.chartPoints.size < 2
            ) {
                state = awaitItem()
            }
            assertTrue(state.hasEnoughChartPoints)
            // (80 + 10) * 10 = 900.0; (80 + 20) * 8 = 800.0
            assertEquals(listOf(900.0, 800.0), state.chartPoints.map { it.valueKg })
            cancelAndIgnoreRemainingEvents()
        }

        val assistedPullup =
            Exercise(
                id = "ex-assisted-pullup",
                nameEs = "Dominadas asistidas",
                nameEn = "Assisted pull-up",
                primaryMuscle = Muscle.LATS,
                secondaryMuscles = listOf(Muscle.BICEPS),
                equipment = Equipment.MACHINE,
                trackingType = TrackingType.ASSISTED_BODYWEIGHT,
                instructionsEs = "",
                instructionsEn = "",
                isCustom = false,
                archived = false,
                createdAt = 1_000L,
                updatedAt = 1_000L
            )
        exerciseRepository.upsertExercise(assistedPullup)
        workoutRepository.saveWorkoutWithExercises(
            completedWorkout(
                id = "w-assist-1",
                name = "Tirón 1",
                startedAt = s1,
                endedAt = s1 + 30 * 60_000L,
                exerciseId = "ex-assisted-pullup",
                sets = listOf(completedSet("s-a1", "we-w-assist-1", 0, SetType.NORMAL, 20.0, 10, s1))
            )
        )
        workoutRepository.saveWorkoutWithExercises(
            completedWorkout(
                id = "w-assist-2",
                name = "Tirón 2",
                startedAt = s2,
                endedAt = s2 + 30 * 60_000L,
                exerciseId = "ex-assisted-pullup",
                sets = listOf(completedSet("s-a2", "we-w-assist-2", 0, SetType.NORMAL, 10.0, 8, s2))
            )
        )

        val assistedViewModel =
            ExerciseDetailViewModel(
                exerciseId = "ex-assisted-pullup",
                exerciseRepository = exerciseRepository,
                workoutRepository = workoutRepository,
                personalRecordRepository = personalRecordRepository,
                settingsRepository = FakeSettingsRepository(Settings()),
                clock = fixedClock,
                zoneId = utc,
                systemLanguageProvider = { "es" },
                bodyMeasurementRepository = FakeBodyMeasurementRepository(bodyWeightKg)
            )

        assistedViewModel.uiState.test {
            assistedViewModel.onSelectMetric(ExerciseChartMetric.SESSION_VOLUME)
            var state = awaitItem()
            while (!state.isLoaded ||
                state.selectedMetric != ExerciseChartMetric.SESSION_VOLUME ||
                state.chartPoints.size < 2
            ) {
                state = awaitItem()
            }
            assertTrue(state.hasEnoughChartPoints)
            // (80 - 20) * 10 = 600.0; (80 - 10) * 8 = 560.0
            assertEquals(listOf(600.0, 560.0), state.chartPoints.map { it.valueKg })
            cancelAndIgnoreRemainingEvents()
        }
    }

    private class MutableProgressClock(private var currentMillis: Long, private val zone: ZoneId) : Clock() {
        fun setMillis(millis: Long) {
            currentMillis = millis
        }

        override fun getZone(): ZoneId = zone

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = Instant.ofEpochMilli(currentMillis)

        override fun millis(): Long = currentMillis
    }

    private fun completedWorkout(
        id: String,
        name: String,
        startedAt: Long,
        endedAt: Long,
        exerciseId: String,
        sets: List<WorkoutSet>
    ): WorkoutWithExercises = WorkoutWithExercises(
        workout =
            Workout(
                id = id,
                name = name,
                routineId = null,
                startedAt = startedAt,
                endedAt = endedAt,
                notes = "",
                status = WorkoutStatus.COMPLETED,
                createdAt = startedAt,
                updatedAt = endedAt
            ),
        exercises =
            listOf(
                WorkoutExerciseWithSets(
                    workoutExercise =
                        WorkoutExercise(
                            id = "we-$id",
                            workoutId = id,
                            exerciseId = exerciseId,
                            position = 0,
                            supersetGroup = null,
                            restSeconds = null,
                            notes = "",
                            createdAt = startedAt,
                            updatedAt = endedAt
                        ),
                    sets = sets
                )
            )
    )

    private fun completedSet(
        id: String,
        workoutExerciseId: String,
        position: Int,
        setType: SetType,
        weightKg: Double,
        reps: Int,
        completedAt: Long
    ): WorkoutSet = WorkoutSet(
        id = id,
        workoutExerciseId = workoutExerciseId,
        position = position,
        setType = setType,
        weightKg = weightKg,
        reps = reps,
        rpe = null,
        durationS = null,
        distanceM = null,
        completed = true,
        completedAt = completedAt,
        createdAt = completedAt,
        updatedAt = completedAt
    )

    private class FakeSettingsRepository(initial: Settings) : SettingsRepository {
        private val state = MutableStateFlow(initial)

        override fun observeSettings(): Flow<Settings> = state

        override suspend fun setLanguage(language: AppLanguage) {
            state.update { it.copy(language = language) }
        }

        override suspend fun setWeightUnit(unit: WeightUnit) {
            state.update { it.copy(weightUnit = unit) }
        }

        override suspend fun setThemeMode(mode: ThemeMode) = Unit

        override suspend fun setDefaultRestSeconds(seconds: Int) = Unit

        override suspend fun setFirstDayOfWeek(dayOfWeek: DayOfWeek) {
            state.update { it.copy(firstDayOfWeek = dayOfWeek) }
        }

        override suspend fun setTimerSoundEnabled(enabled: Boolean) = Unit

        override suspend fun setTimerVibrationEnabled(enabled: Boolean) = Unit
    }

    private class FakeBodyMeasurementRepository(weightKg: Double?) : BodyMeasurementRepository {
        private val latest =
            MutableStateFlow(
                weightKg?.let {
                    BodyMeasurement(
                        id = "bm-1",
                        measuredAt = 1_000L,
                        weightKg = it,
                        bodyFatPct = null,
                        neckCm = null,
                        chestCm = null,
                        waistCm = null,
                        hipsCm = null,
                        armLCm = null,
                        armRCm = null,
                        thighLCm = null,
                        thighRCm = null,
                        calfCm = null,
                        notes = "",
                        createdAt = 1_000L,
                        updatedAt = 1_000L
                    )
                }
            )

        override fun observeMeasurements(): Flow<List<BodyMeasurement>> = flowOf(emptyList())

        override fun observeLatestMeasurement(): Flow<BodyMeasurement?> = latest

        override suspend fun getMeasurementById(id: String): BodyMeasurement? = null

        override suspend fun upsertMeasurement(measurement: BodyMeasurement) = Unit

        override suspend fun deleteMeasurement(id: String) = Unit

        override fun observeProgressPhotos(): Flow<List<ProgressPhoto>> = flowOf(emptyList())

        override fun observePhotosForMeasurement(measurementId: String): Flow<List<ProgressPhoto>> = flowOf(emptyList())

        override suspend fun upsertPhoto(photo: ProgressPhoto) = Unit

        override suspend fun deletePhoto(id: String) = Unit
    }
}
