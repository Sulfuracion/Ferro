package com.davidguijo.ferro.core.domain

import com.davidguijo.ferro.core.domain.model.ExerciseBestValue
import com.davidguijo.ferro.core.domain.model.ExerciseChartMetric
import com.davidguijo.ferro.core.domain.model.ExerciseProgressSetRow
import com.davidguijo.ferro.core.domain.model.ExerciseRecordDetail
import com.davidguijo.ferro.core.domain.model.ExerciseSessionMetricRow
import com.davidguijo.ferro.core.domain.model.Muscle
import com.davidguijo.ferro.core.domain.model.MuscleExerciseSetAggregate
import com.davidguijo.ferro.core.domain.model.MuscleLastTrainedAggregate
import com.davidguijo.ferro.core.domain.model.PersonalRecord
import com.davidguijo.ferro.core.domain.model.ProgressTimeRange
import com.davidguijo.ferro.core.domain.model.RecordType
import com.davidguijo.ferro.core.domain.model.RecoveryStatus
import com.davidguijo.ferro.core.domain.model.RepMaxEntry
import com.davidguijo.ferro.core.domain.model.SetType
import com.davidguijo.ferro.core.domain.model.TrackingType
import com.davidguijo.ferro.core.domain.model.WorkoutSessionAggregate
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressCalculationsTest {
    private val utc = ZoneOffset.UTC

    private fun epochMillis(year: Int, month: Int, day: Int, hour: Int = 10): Long =
        LocalDate.of(year, month, day).atTime(hour, 0).toInstant(utc).toEpochMilli()

    @Test
    fun `timeRangeStartMillis calcula rangos relativos y null para ALL`() {
        val now = epochMillis(2026, 11, 21, 15)

        assertEquals(
            LocalDate.of(2026, 10, 21).atStartOfDay(utc).toInstant().toEpochMilli(),
            ProgressCalculations.timeRangeStartMillis(ProgressTimeRange.ONE_MONTH, now, utc)
        )
        assertEquals(
            LocalDate.of(2026, 8, 21).atStartOfDay(utc).toInstant().toEpochMilli(),
            ProgressCalculations.timeRangeStartMillis(ProgressTimeRange.THREE_MONTHS, now, utc)
        )
        assertEquals(
            LocalDate.of(2025, 11, 21).atStartOfDay(utc).toInstant().toEpochMilli(),
            ProgressCalculations.timeRangeStartMillis(ProgressTimeRange.ONE_YEAR, now, utc)
        )
        assertNull(ProgressCalculations.timeRangeStartMillis(ProgressTimeRange.ALL, now, utc))
    }

    @Test
    fun `buildExerciseChartSeries filtra nulos o cero y ordena cronologicamente`() {
        val rows =
            listOf(
                ExerciseSessionMetricRow(
                    workoutId = "w2",
                    startedAt = epochMillis(2026, 11, 15),
                    estimated1RmKg = 120.0,
                    maxWeightKg = 100.0,
                    bestSetVolumeKg = 600.0,
                    sessionVolumeKg = 1_800.0
                ),
                ExerciseSessionMetricRow(
                    workoutId = "w1",
                    startedAt = epochMillis(2026, 11, 10),
                    estimated1RmKg = null,
                    maxWeightKg = 90.0,
                    bestSetVolumeKg = 0.0,
                    sessionVolumeKg = 1_400.0
                )
            )

        val est1Rm = ProgressCalculations.buildExerciseChartSeries(rows, ExerciseChartMetric.ESTIMATED_1RM)
        assertEquals(listOf("w2"), est1Rm.map { it.workoutId })
        assertEquals(120.0, est1Rm.first().valueKg, 1e-4)

        val maxWeight = ProgressCalculations.buildExerciseChartSeries(rows, ExerciseChartMetric.MAX_WEIGHT)
        assertEquals(listOf("w1", "w2"), maxWeight.map { it.workoutId })
        assertEquals(listOf(90.0, 100.0), maxWeight.map { it.valueKg })

        val bestSet = ProgressCalculations.buildExerciseChartSeries(rows, ExerciseChartMetric.BEST_SET_VOLUME)
        assertEquals(listOf("w2"), bestSet.map { it.workoutId })

        val sessionVol = ProgressCalculations.buildExerciseChartSeries(rows, ExerciseChartMetric.SESSION_VOLUME)
        assertEquals(listOf(1_400.0, 1_800.0), sessionVol.map { it.valueKg })
    }

    @Test
    fun `selectBestRecordsByType respeta menor es mejor en asistido y orden fijo`() {
        val records =
            listOf(
                recordDetail("r1", RecordType.MAX_WEIGHT, 30.0, 1_000L),
                recordDetail("r2", RecordType.MAX_WEIGHT, 15.0, 2_000L),
                recordDetail("r3", RecordType.MAX_REPS_AT_WEIGHT, 10.0, 3_000L),
                recordDetail("r4", RecordType.MAX_REPS_AT_WEIGHT, 14.0, 4_000L)
            )

        val assistedBest =
            ProgressCalculations.selectBestRecordsByType(records, TrackingType.ASSISTED_BODYWEIGHT)
        assertEquals(
            listOf(RecordType.MAX_WEIGHT, RecordType.MAX_REPS_AT_WEIGHT),
            assistedBest.map {
                it.record.recordType
            }
        )
        assertEquals(15.0, assistedBest[0].record.value, 1e-4)
        assertEquals(14.0, assistedBest[1].record.value, 1e-4)

        val weightedBest = ProgressCalculations.selectBestRecordsByType(records, TrackingType.WEIGHT_REPS)
        assertEquals(30.0, weightedBest[0].record.value, 1e-4)
    }

    @Test
    fun `buildRepMaxTable mantiene rango 1 a 12 y elige mayor peso por rep`() {
        val table =
            ProgressCalculations.buildRepMaxTable(
                listOf(
                    RepMaxEntry(reps = 0, weightKg = 100.0, achievedAt = 1_000L),
                    RepMaxEntry(reps = 13, weightKg = 70.0, achievedAt = 1_000L),
                    RepMaxEntry(reps = 5, weightKg = 95.0, achievedAt = 1_000L),
                    RepMaxEntry(reps = 5, weightKg = 100.0, achievedAt = 2_000L),
                    RepMaxEntry(reps = 1, weightKg = 120.0, achievedAt = 3_000L)
                )
            )

        assertEquals(setOf(1, 5), table.keys)
        assertEquals(120.0, table.getValue(1).weightKg, 1e-4)
        assertEquals(100.0, table.getValue(5).weightKg, 1e-4)
    }

    @Test
    fun `computeWeeklyVolumeSeries y computeProgressSummaryStats devuelven 12 semanas y duracion media`() {
        // Sábado 21 nov 2026 -> semana lunes 16 nov..domingo 22 nov
        val now = epochMillis(2026, 11, 21, 18)
        val sessions =
            listOf(
                WorkoutSessionAggregate(
                    workoutId = "w1",
                    startedAt = epochMillis(2026, 11, 17, 10),
                    endedAt = epochMillis(2026, 11, 17, 11),
                    volumeKg = 5_000.0
                ),
                WorkoutSessionAggregate(
                    workoutId = "w2",
                    startedAt = epochMillis(2026, 11, 19, 10),
                    endedAt = epochMillis(2026, 11, 19, 10) + 40 * 60_000L,
                    volumeKg = 4_000.0
                ),
                WorkoutSessionAggregate(
                    workoutId = "w3",
                    startedAt = epochMillis(2026, 11, 10, 10),
                    endedAt = epochMillis(2026, 11, 10, 10) + 50 * 60_000L,
                    volumeKg = 6_000.0
                )
            )

        val weekly =
            ProgressCalculations.computeWeeklyVolumeSeries(
                sessions = sessions,
                nowMillis = now,
                firstDayOfWeek = DayOfWeek.MONDAY,
                weeksCount = 12,
                zoneId = utc
            )
        assertEquals(12, weekly.size)
        assertEquals(LocalDate.of(2026, 11, 16), weekly.last().weekStart)
        assertEquals(9_000.0, weekly.last().volumeKg, 1e-4)
        assertEquals(2, weekly.last().workoutCount)
        assertEquals(6_000.0, weekly[10].volumeKg, 1e-4)
        assertEquals(1, weekly[10].workoutCount)
        assertTrue(weekly.take(10).all { it.volumeKg == 0.0 && it.workoutCount == 0 })

        val summary = ProgressCalculations.computeProgressSummaryStats(weekly, sessions)
        assertEquals(2, summary.workoutsThisWeek)
        assertEquals(3, summary.totalWorkoutsInWindow)
        assertEquals(0.25, summary.avgWorkoutsPerWeek, 1e-4)
        assertEquals(50, summary.avgDurationMinutes)
    }

    @Test
    fun `computeWeeklyVolumeChartSeries con datos en 2 ultimas semanas recorta iniciales y mantiene media`() {
        val nowInstant = LocalDate.of(2026, 11, 21).atTime(18, 0).toInstant(utc)
        val clock = Clock.fixed(nowInstant, utc)
        val sessions =
            listOf(
                WorkoutSessionAggregate(
                    workoutId = "w-prev",
                    startedAt = epochMillis(2026, 11, 10, 10),
                    endedAt = epochMillis(2026, 11, 10, 11),
                    volumeKg = 6_000.0
                ),
                WorkoutSessionAggregate(
                    workoutId = "w-curr",
                    startedAt = epochMillis(2026, 11, 17, 10),
                    endedAt = epochMillis(2026, 11, 17, 11),
                    volumeKg = 9_000.0
                )
            )

        val chartSeries =
            ProgressCalculations.computeWeeklyVolumeChartSeries(
                sessions = sessions,
                clock = clock,
                firstDayOfWeek = DayOfWeek.MONDAY
            )

        assertEquals(2, chartSeries.size)
        assertEquals(LocalDate.of(2026, 11, 9), chartSeries[0].weekStart)
        assertEquals(6_000.0, chartSeries[0].volumeKg, 1e-4)
        assertEquals(LocalDate.of(2026, 11, 16), chartSeries[1].weekStart)
        assertEquals(9_000.0, chartSeries[1].volumeKg, 1e-4)

        val full12 =
            ProgressCalculations.computeWeeklyVolumeSeries(
                sessions = sessions,
                nowMillis = clock.millis(),
                firstDayOfWeek = DayOfWeek.MONDAY,
                zoneId = clock.zone
            )
        val summary = ProgressCalculations.computeProgressSummaryStats(full12, sessions)
        assertEquals(2.0 / 12.0, summary.avgWorkoutsPerWeek, 1e-4)
    }

    @Test
    fun `computeWeeklyVolumeChartSeries conserva semana vacia intermedia y final hasta la semana actual`() {
        val nowInstant = LocalDate.of(2026, 11, 21).atTime(18, 0).toInstant(utc)
        val clock = Clock.fixed(nowInstant, utc)

        // Entreno hace 2 semanas (semana del 2 nov) y esta semana (semana del 16 nov), sin datos en la del 9 nov
        val sessionsWithGap =
            listOf(
                WorkoutSessionAggregate(
                    workoutId = "w-2ago",
                    startedAt = epochMillis(2026, 11, 4, 10),
                    endedAt = epochMillis(2026, 11, 4, 11),
                    volumeKg = 4_000.0
                ),
                WorkoutSessionAggregate(
                    workoutId = "w-curr",
                    startedAt = epochMillis(2026, 11, 18, 10),
                    endedAt = epochMillis(2026, 11, 18, 11),
                    volumeKg = 5_000.0
                )
            )
        val withGap =
            ProgressCalculations.computeWeeklyVolumeChartSeries(
                sessions = sessionsWithGap,
                clock = clock,
                firstDayOfWeek = DayOfWeek.MONDAY
            )
        assertEquals(3, withGap.size)
        assertEquals(4_000.0, withGap[0].volumeKg, 1e-4)
        assertEquals(0.0, withGap[1].volumeKg, 1e-4)
        assertEquals(0, withGap[1].workoutCount)
        assertEquals(5_000.0, withGap[2].volumeKg, 1e-4)

        // Entreno solo hace 2 semanas (ni la pasada ni la actual tienen datos) -> 3 semanas [4000, 0, 0]
        val onlyPast =
            ProgressCalculations.computeWeeklyVolumeChartSeries(
                sessions = sessionsWithGap.take(1),
                clock = clock,
                firstDayOfWeek = DayOfWeek.MONDAY
            )
        assertEquals(3, onlyPast.size)
        assertEquals(listOf(4_000.0, 0.0, 0.0), onlyPast.map { it.volumeKg })
    }

    @Test
    fun `computeWeeklyVolumeChartSeries sin datos o solo con volumen cero devuelve lista vacia`() {
        val clock = Clock.fixed(LocalDate.of(2026, 11, 21).atTime(18, 0).toInstant(utc), utc)

        assertTrue(
            ProgressCalculations.computeWeeklyVolumeChartSeries(
                sessions = emptyList(),
                clock = clock,
                firstDayOfWeek = DayOfWeek.MONDAY
            ).isEmpty()
        )

        val zeroVolumeSessions =
            listOf(
                WorkoutSessionAggregate(
                    workoutId = "w-zero",
                    startedAt = epochMillis(2026, 11, 19, 10),
                    endedAt = epochMillis(2026, 11, 19, 11),
                    volumeKg = 0.0
                )
            )
        assertTrue(
            ProgressCalculations.computeWeeklyVolumeChartSeries(
                sessions = zeroVolumeSessions,
                clock = clock,
                firstDayOfWeek = DayOfWeek.MONDAY
            ).isEmpty()
        )
    }

    @Test
    fun `computeWeeklyVolumeChartSeries con 12 semanas completas devuelve las 12 semanas`() {
        val currentMonday = LocalDate.of(2026, 11, 16)
        val clock = Clock.fixed(LocalDate.of(2026, 11, 21).atTime(18, 0).toInstant(utc), utc)
        val sessions =
            (0 until 12).map { weeksBack ->
                val day = currentMonday.minusWeeks(weeksBack.toLong()).plusDays(1)
                val start = day.atTime(10, 0).toInstant(utc).toEpochMilli()
                WorkoutSessionAggregate(
                    workoutId = "w-$weeksBack",
                    startedAt = start,
                    endedAt = start + 3_600_000L,
                    volumeKg = 1_000.0 * (weeksBack + 1)
                )
            }

        val chartSeries =
            ProgressCalculations.computeWeeklyVolumeChartSeries(
                sessions = sessions,
                clock = clock,
                firstDayOfWeek = DayOfWeek.MONDAY
            )

        assertEquals(12, chartSeries.size)
        assertEquals(currentMonday.minusWeeks(11), chartSeries.first().weekStart)
        assertEquals(currentMonday, chartSeries.last().weekStart)
    }

    @Test
    fun `computeWeeklyVolumeChartSeries respeta cambio de hora DST y primer dia de semana configurado`() {
        val madridZone = ZoneId.of("Europe/Madrid")
        // Cambio de hora de verano en 2026: domingo 29 de marzo; cambio de invierno: domingo 25 de octubre
        // Domingo 1 nov 2026 22:00 Madrid
        val autumnClock =
            Clock.fixed(
                LocalDateTime.of(2026, 11, 1, 22, 0).atZone(madridZone).toInstant(),
                madridZone
            )
        val autumnSessions =
            listOf(
                // Lunes 26 oct 00:30 Madrid (semana del 26 oct en lunes; del 25 oct en domingo)
                WorkoutSessionAggregate(
                    workoutId = "w-oct",
                    startedAt = LocalDateTime.of(2026, 10, 26, 0, 30).atZone(madridZone).toInstant().toEpochMilli(),
                    endedAt = LocalDateTime.of(2026, 10, 26, 1, 30).atZone(madridZone).toInstant().toEpochMilli(),
                    volumeKg = 3_000.0
                )
            )

        val mondayStart =
            ProgressCalculations.computeWeeklyVolumeChartSeries(
                sessions = autumnSessions,
                clock = autumnClock,
                firstDayOfWeek = DayOfWeek.MONDAY
            )
        // Con lunes: semana 26 oct..1 nov es la semana actual -> 1 semana
        assertEquals(1, mondayStart.size)
        assertEquals(LocalDate.of(2026, 10, 26), mondayStart.single().weekStart)

        val sundayStart =
            ProgressCalculations.computeWeeklyVolumeChartSeries(
                sessions = autumnSessions,
                clock = autumnClock,
                firstDayOfWeek = DayOfWeek.SUNDAY
            )
        // Con domingo: 26 oct pertenece a la semana 25..31 oct, y 1 nov ya es semana 1..7 nov -> 2 semanas
        assertEquals(2, sundayStart.size)
        assertEquals(LocalDate.of(2026, 10, 25), sundayStart[0].weekStart)
        assertEquals(3_000.0, sundayStart[0].volumeKg, 1e-4)
        assertEquals(LocalDate.of(2026, 11, 1), sundayStart[1].weekStart)
        assertEquals(0.0, sundayStart[1].volumeKg, 1e-4)

        // Cambio de primavera (domingo 29 marzo 2026)
        val springClock =
            Clock.fixed(
                LocalDateTime.of(2026, 4, 3, 18, 0).atZone(madridZone).toInstant(),
                madridZone
            )
        val springSessions =
            listOf(
                WorkoutSessionAggregate(
                    workoutId = "w-mar",
                    startedAt = LocalDateTime.of(2026, 3, 29, 23, 0).atZone(madridZone).toInstant().toEpochMilli(),
                    endedAt = LocalDateTime.of(2026, 3, 29, 23, 45).atZone(madridZone).toInstant().toEpochMilli(),
                    volumeKg = 2_500.0
                )
            )
        val springSeries =
            ProgressCalculations.computeWeeklyVolumeChartSeries(
                sessions = springSessions,
                clock = springClock,
                firstDayOfWeek = DayOfWeek.MONDAY
            )
        assertEquals(2, springSeries.size)
        assertEquals(LocalDate.of(2026, 3, 23), springSeries[0].weekStart)
        assertEquals(LocalDate.of(2026, 3, 30), springSeries[1].weekStart)
    }

    @Test
    fun `volumen semanal en kg y lb se formatea coherentemente en ambos idiomas`() {
        val clock = Clock.fixed(LocalDate.of(2026, 11, 21).atTime(18, 0).toInstant(utc), utc)
        val sessions =
            listOf(
                WorkoutSessionAggregate(
                    workoutId = "w-1",
                    startedAt = epochMillis(2026, 11, 17, 10),
                    endedAt = epochMillis(2026, 11, 17, 11),
                    volumeKg = 9_000.0
                )
            )
        val chartSeries =
            ProgressCalculations.computeWeeklyVolumeChartSeries(
                sessions = sessions,
                clock = clock,
                firstDayOfWeek = DayOfWeek.MONDAY
            )
        val volumeKg = chartSeries.single().volumeKg
        val localeEs = Locale.forLanguageTag("es-ES")
        val localeEn = Locale.US

        assertEquals("9k kg", Units.formatCompactWeightFromKg(volumeKg, WeightUnit.KG, localeEs))
        assertEquals("9k kg", Units.formatCompactWeightFromKg(volumeKg, WeightUnit.KG, localeEn))
        // 9000 kg = 19841.6 lb -> 19,8k lb / 19.8k lb
        assertEquals("19,8k lb", Units.formatCompactWeightFromKg(volumeKg, WeightUnit.LB, localeEs))
        assertEquals("19.8k lb", Units.formatCompactWeightFromKg(volumeKg, WeightUnit.LB, localeEn))
    }

    @Test
    fun `computeMuscleVolumeComparison pondera principal 1 y secundarios 0,5 frente a media 4 semanas`() {
        // Sábado 21 nov 2026 -> semana actual: 16 nov..22 nov
        val now = epochMillis(2026, 11, 21, 18)
        val rows =
            listOf(
                // Esta semana: 4 series press banca -> CHEST +4.0, TRICEPS +2.0, SHOULDERS +2.0
                MuscleExerciseSetAggregate(
                    workoutStartedAt = epochMillis(2026, 11, 18),
                    primaryMuscle = Muscle.CHEST,
                    secondaryMuscles = listOf(Muscle.TRICEPS, Muscle.SHOULDERS),
                    completedSetCount = 4
                ),
                // Hace 1 semana: 8 series press banca -> CHEST +8.0, TRICEPS +4.0, SHOULDERS +4.0
                MuscleExerciseSetAggregate(
                    workoutStartedAt = epochMillis(2026, 11, 11),
                    primaryMuscle = Muscle.CHEST,
                    secondaryMuscles = listOf(Muscle.TRICEPS, Muscle.SHOULDERS),
                    completedSetCount = 8
                ),
                // Hace 3 semanas: 4 series curl -> BICEPS +4.0
                MuscleExerciseSetAggregate(
                    workoutStartedAt = epochMillis(2026, 10, 28),
                    primaryMuscle = Muscle.BICEPS,
                    secondaryMuscles = emptyList(),
                    completedSetCount = 4
                ),
                // Hace 5 semanas (fuera de ventana de 4 anteriores): no debe contar
                MuscleExerciseSetAggregate(
                    workoutStartedAt = epochMillis(2026, 10, 14),
                    primaryMuscle = Muscle.QUADS,
                    secondaryMuscles = emptyList(),
                    completedSetCount = 10
                )
            )

        val comparison =
            ProgressCalculations.computeMuscleVolumeComparison(
                rows = rows,
                nowMillis = now,
                firstDayOfWeek = DayOfWeek.MONDAY,
                zoneId = utc
            )
        val byMuscle = comparison.associateBy { it.muscle }

        assertNull(byMuscle[Muscle.QUADS])
        assertEquals(4.0, byMuscle.getValue(Muscle.CHEST).thisWeekSets, 1e-4)
        assertEquals(2.0, byMuscle.getValue(Muscle.CHEST).previous4WeeksAvgSets, 1e-4)
        assertEquals(2.0, byMuscle.getValue(Muscle.TRICEPS).thisWeekSets, 1e-4)
        assertEquals(1.0, byMuscle.getValue(Muscle.TRICEPS).previous4WeeksAvgSets, 1e-4)
        assertEquals(0.0, byMuscle.getValue(Muscle.BICEPS).thisWeekSets, 1e-4)
        assertEquals(1.0, byMuscle.getValue(Muscle.BICEPS).previous4WeeksAvgSets, 1e-4)
    }

    @Test
    fun `computeMuscleRecovery clasifica reciente menor 48h, 48 a 72h y listo mayor 72h`() {
        val now = epochMillis(2026, 11, 21, 18)
        val hourMs = 3_600_000L

        val rows =
            listOf(
                // Hace 20 horas -> RECENT
                MuscleLastTrainedAggregate(
                    primaryMuscle = Muscle.CHEST,
                    secondaryMuscles = listOf(Muscle.TRICEPS),
                    lastTrainedAt = now - 20 * hourMs
                ),
                // Hace 60 horas -> RECOVERING_48_72H
                MuscleLastTrainedAggregate(
                    primaryMuscle = Muscle.QUADS,
                    secondaryMuscles = listOf(Muscle.GLUTES),
                    lastTrainedAt = now - 60 * hourMs
                ),
                // Hace 96 horas -> READY
                MuscleLastTrainedAggregate(
                    primaryMuscle = Muscle.LATS,
                    secondaryMuscles = emptyList(),
                    lastTrainedAt = now - 96 * hourMs
                )
            )

        val recovery = ProgressCalculations.computeMuscleRecovery(rows, now, utc)
        val byMuscle = recovery.associateBy { it.muscle }

        assertEquals(RecoveryStatus.RECENT, byMuscle.getValue(Muscle.CHEST).status)
        assertEquals(RecoveryStatus.RECENT, byMuscle.getValue(Muscle.TRICEPS).status)
        assertEquals(RecoveryStatus.RECOVERING_48_72H, byMuscle.getValue(Muscle.QUADS).status)
        assertEquals(RecoveryStatus.RECOVERING_48_72H, byMuscle.getValue(Muscle.GLUTES).status)
        assertEquals(RecoveryStatus.READY, byMuscle.getValue(Muscle.LATS).status)
        assertEquals(4, byMuscle.getValue(Muscle.LATS).daysSinceLastTrained)
        // Ordenado por más reciente primero
        assertEquals(Muscle.CHEST, recovery.first().muscle)
        assertEquals(Muscle.LATS, recovery.last().muscle)
    }

    @Test
    fun `computeExerciseProgressSummaries excluye ejercicios sin series o solo con WARMUP`() {
        val clock = Clock.fixed(LocalDate.of(2026, 11, 21).atTime(18, 0).toInstant(utc), utc)
        assertTrue(ProgressCalculations.computeExerciseProgressSummaries(emptyList(), clock).isEmpty())

        val rows =
            listOf(
                exerciseProgressRow(
                    exerciseId = "ex-warmup",
                    nameEs = "Sentadilla",
                    nameEn = "Squat",
                    trackingType = TrackingType.WEIGHT_REPS,
                    startedAt = epochMillis(2026, 11, 20),
                    setType = SetType.WARMUP,
                    weightKg = 60.0,
                    reps = 8,
                    completed = true
                ),
                exerciseProgressRow(
                    exerciseId = "ex-incomplete",
                    nameEs = "Peso muerto",
                    nameEn = "Deadlift",
                    trackingType = TrackingType.WEIGHT_REPS,
                    startedAt = epochMillis(2026, 11, 21),
                    setType = SetType.NORMAL,
                    weightKg = 140.0,
                    reps = 5,
                    completed = false
                )
            )

        assertTrue(ProgressCalculations.computeExerciseProgressSummaries(rows, clock).isEmpty())
    }

    @Test
    fun `computeExerciseProgressSummaries cubre los 6 tipos de registro, Epley 1 a 12, kg y lb, y orden por fecha`() {
        val clock = Clock.fixed(LocalDate.of(2026, 11, 21).atTime(18, 0).toInstant(utc), utc)
        val rows =
            listOf(
                // 1. WEIGHT_REPS (hace 1 día): serie >12 reps ignorada por Epley; gana 100kg x 5 (116.67 kg)
                exerciseProgressRow(
                    exerciseId = "ex-bench",
                    nameEs = "Press banca",
                    nameEn = "Bench press",
                    trackingType = TrackingType.WEIGHT_REPS,
                    startedAt = epochMillis(2026, 11, 20, 10),
                    endedAt = epochMillis(2026, 11, 20, 11),
                    weightKg = 100.0,
                    reps = 5
                ),
                exerciseProgressRow(
                    exerciseId = "ex-bench",
                    nameEs = "Press banca",
                    nameEn = "Bench press",
                    trackingType = TrackingType.WEIGHT_REPS,
                    startedAt = epochMillis(2026, 11, 20, 10),
                    endedAt = epochMillis(2026, 11, 20, 11),
                    weightKg = 90.0,
                    reps = 15
                ),
                // Warmup posterior en otro día no debe actualizar fecha ni mejor marca
                exerciseProgressRow(
                    exerciseId = "ex-bench",
                    nameEs = "Press banca",
                    nameEn = "Bench press",
                    trackingType = TrackingType.WEIGHT_REPS,
                    startedAt = epochMillis(2026, 11, 21, 9),
                    setType = SetType.WARMUP,
                    weightKg = 150.0,
                    reps = 1
                ),
                // 1b. WEIGHT_REPS solo con >12 reps -> fallback a MaxWeight
                exerciseProgressRow(
                    exerciseId = "ex-lat-raise",
                    nameEs = "Elevaciones laterales",
                    nameEn = "Lateral raise",
                    trackingType = TrackingType.WEIGHT_REPS,
                    startedAt = epochMillis(2026, 11, 15, 10),
                    weightKg = 12.0,
                    reps = 15
                ),
                // 2. BODYWEIGHT_REPS (hoy)
                exerciseProgressRow(
                    exerciseId = "ex-pushup",
                    nameEs = "Flexiones",
                    nameEn = "Push-ups",
                    trackingType = TrackingType.BODYWEIGHT_REPS,
                    startedAt = epochMillis(2026, 11, 21, 12),
                    reps = 25
                ),
                // 3. WEIGHTED_BODYWEIGHT (hace 2 días): +20 kg gana a 0 kg
                exerciseProgressRow(
                    exerciseId = "ex-dips",
                    nameEs = "Fondos lastrados",
                    nameEn = "Weighted dips",
                    trackingType = TrackingType.WEIGHTED_BODYWEIGHT,
                    startedAt = epochMillis(2026, 11, 19, 10),
                    weightKg = 20.0,
                    reps = 8
                ),
                // 4. ASSISTED_BODYWEIGHT (hace 3 días): menor asistencia gana (10 kg < 25 kg)
                exerciseProgressRow(
                    exerciseId = "ex-assisted-pullup",
                    nameEs = "Dominadas asistidas",
                    nameEn = "Assisted pull-up",
                    trackingType = TrackingType.ASSISTED_BODYWEIGHT,
                    startedAt = epochMillis(2026, 11, 18, 10),
                    weightKg = 25.0,
                    reps = 8
                ),
                exerciseProgressRow(
                    exerciseId = "ex-assisted-pullup",
                    nameEs = "Dominadas asistidas",
                    nameEn = "Assisted pull-up",
                    trackingType = TrackingType.ASSISTED_BODYWEIGHT,
                    startedAt = epochMillis(2026, 11, 18, 10),
                    weightKg = 10.0,
                    reps = 6
                ),
                // 5. DURATION (hace 4 días)
                exerciseProgressRow(
                    exerciseId = "ex-plank",
                    nameEs = "Plancha",
                    nameEn = "Plank",
                    trackingType = TrackingType.DURATION,
                    startedAt = epochMillis(2026, 11, 17, 10),
                    durationS = 95
                ),
                // 6. DISTANCE_DURATION (hace 5 días)
                exerciseProgressRow(
                    exerciseId = "ex-run",
                    nameEs = "Carrera",
                    nameEn = "Run",
                    trackingType = TrackingType.DISTANCE_DURATION,
                    startedAt = epochMillis(2026, 11, 16, 10),
                    durationS = 1_500,
                    distanceM = 5_000.0
                )
            )

        val summaries = ProgressCalculations.computeExerciseProgressSummaries(rows, clock, isSpanish = true)
        assertEquals(
            listOf(
                "ex-pushup",
                "ex-bench",
                "ex-dips",
                "ex-assisted-pullup",
                "ex-plank",
                "ex-run",
                "ex-lat-raise"
            ),
            summaries.map { it.exerciseId }
        )

        val byId = summaries.associateBy { it.exerciseId }
        assertEquals(0, byId.getValue("ex-pushup").daysSinceLastTrained)
        assertEquals(ExerciseBestValue.MaxReps(25), byId.getValue("ex-pushup").bestValue)

        val benchSummary = byId.getValue("ex-bench")
        assertEquals(1, benchSummary.daysSinceLastTrained)
        val benchBest = benchSummary.bestValue as ExerciseBestValue.Estimated1Rm
        assertEquals(100.0 * (1.0 + 5.0 / 30.0), benchBest.valueKg, 1e-4)
        assertEquals(
            "116,5 kg",
            Units.formatWeight(
                weightKg = benchBest.valueKg,
                unit = WeightUnit.KG,
                locale = Locale.forLanguageTag("es-ES"),
                includeUnit = true
            )
        )
        assertEquals("257 lb", Units.formatWeight(benchBest.valueKg, WeightUnit.LB, Locale.US, includeUnit = true))

        assertEquals(ExerciseBestValue.MaxWeight(12.0), byId.getValue("ex-lat-raise").bestValue)
        assertEquals(ExerciseBestValue.MaxExtraWeight(20.0), byId.getValue("ex-dips").bestValue)
        assertEquals(ExerciseBestValue.MinAssistance(10.0), byId.getValue("ex-assisted-pullup").bestValue)
        assertEquals(ExerciseBestValue.MaxDuration(95), byId.getValue("ex-plank").bestValue)
        assertEquals(ExerciseBestValue.MaxDistance(5_000.0), byId.getValue("ex-run").bestValue)
        assertEquals("5 km", Units.formatDistance(5_000.0, Locale.US))

        // Búsqueda normalizada (sin tildes ni mayúsculas) en español e inglés
        val filteredEs =
            ProgressCalculations.filterExerciseProgressSummaries(
                summaries = summaries,
                query = "  DOMINÁDAS ",
                isSpanish = true
            )
        assertEquals(listOf("ex-assisted-pullup"), filteredEs.map { it.exerciseId })
        val filteredEn = ProgressCalculations.filterExerciseProgressSummaries(summaries, "weighted", isSpanish = false)
        assertEquals(listOf("ex-dips"), filteredEn.map { it.exerciseId })
    }

    private fun exerciseProgressRow(
        exerciseId: String,
        nameEs: String,
        nameEn: String,
        trackingType: TrackingType,
        startedAt: Long,
        endedAt: Long? = startedAt,
        setType: SetType = SetType.NORMAL,
        weightKg: Double? = null,
        reps: Int? = null,
        durationS: Int? = null,
        distanceM: Double? = null,
        completed: Boolean = true
    ): ExerciseProgressSetRow = ExerciseProgressSetRow(
        exerciseId = exerciseId,
        nameEs = nameEs,
        nameEn = nameEn,
        trackingType = trackingType,
        workoutStartedAt = startedAt,
        workoutEndedAt = endedAt,
        setType = setType,
        weightKg = weightKg,
        reps = reps,
        durationS = durationS,
        distanceM = distanceM,
        completed = completed
    )

    private fun recordDetail(id: String, type: RecordType, value: Double, achievedAt: Long): ExerciseRecordDetail =
        ExerciseRecordDetail(
            record =
                PersonalRecord(
                    id = id,
                    exerciseId = "ex-1",
                    recordType = type,
                    value = value,
                    workoutSetId = "set-$id",
                    achievedAt = achievedAt,
                    createdAt = achievedAt,
                    updatedAt = achievedAt
                ),
            weightKg = value,
            reps = 5,
            durationS = null,
            distanceM = null
        )
}
