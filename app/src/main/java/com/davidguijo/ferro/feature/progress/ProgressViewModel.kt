package com.davidguijo.ferro.feature.progress

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.davidguijo.ferro.core.domain.ProgressCalculations
import com.davidguijo.ferro.core.domain.WeightUnit
import com.davidguijo.ferro.core.domain.localDateBoundaryTickerFlow
import com.davidguijo.ferro.core.domain.model.ExerciseProgressSummary
import com.davidguijo.ferro.core.domain.model.MuscleRecoveryItem
import com.davidguijo.ferro.core.domain.model.MuscleVolumeComparison
import com.davidguijo.ferro.core.domain.model.ProgressSummaryStats
import com.davidguijo.ferro.core.domain.model.WeeklyVolumePoint
import com.davidguijo.ferro.core.domain.repository.BodyMeasurementRepository
import com.davidguijo.ferro.core.domain.repository.SettingsRepository
import com.davidguijo.ferro.core.domain.repository.WorkoutRepository
import com.davidguijo.ferro.core.domain.resolveIsSpanish
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

sealed interface ProgressNavigationEvent {
    data class OpenExerciseDetail(val exerciseId: String) : ProgressNavigationEvent
}

data class ProgressUiState(
    val isLoaded: Boolean = false,
    val hasError: Boolean = false,
    val weightUnit: WeightUnit = WeightUnit.KG,
    val isSpanish: Boolean = true,
    val summaryStats: ProgressSummaryStats =
        ProgressSummaryStats(
            workoutsThisWeek = 0,
            avgWorkoutsPerWeek = 0.0,
            avgDurationMinutes = null,
            totalWorkoutsInWindow = 0
        ),
    val weeklyVolume: List<WeeklyVolumePoint> = emptyList(),
    val muscleVolumeComparison: List<MuscleVolumeComparison> = emptyList(),
    val muscleRecovery: List<MuscleRecoveryItem> = emptyList(),
    val exerciseQuery: String = "",
    val exercises: List<ExerciseProgressSummary> = emptyList(),
    val totalExercisesCount: Int = 0
) {
    val hasAnyData: Boolean
        get() =
            summaryStats.totalWorkoutsInWindow > 0 ||
                muscleVolumeComparison.isNotEmpty() ||
                muscleRecovery.isNotEmpty() ||
                totalExercisesCount > 0

    val hasWeeklyVolumeData: Boolean
        get() = weeklyVolume.any { it.volumeKg > 0.0 }
}

private data class ProgressBaseState(
    val weightUnit: WeightUnit,
    val isSpanish: Boolean,
    val summaryStats: ProgressSummaryStats,
    val weeklyVolume: List<WeeklyVolumePoint>,
    val muscleVolumeComparison: List<MuscleVolumeComparison>,
    val muscleRecovery: List<MuscleRecoveryItem>,
    val allExercises: List<ExerciseProgressSummary>
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ProgressViewModel
internal constructor(
    workoutRepository: WorkoutRepository,
    settingsRepository: SettingsRepository,
    private val clock: Clock,
    private val zoneId: ZoneId,
    bodyMeasurementRepository: BodyMeasurementRepository? = null,
    private val systemLanguageProvider: () -> String = { Locale.getDefault().language }
) : ViewModel() {
    @Inject
    constructor(
        workoutRepository: WorkoutRepository,
        settingsRepository: SettingsRepository,
        bodyMeasurementRepository: BodyMeasurementRepository,
        clock: Clock
    ) : this(
        workoutRepository = workoutRepository,
        settingsRepository = settingsRepository,
        clock = clock,
        zoneId = ZoneId.systemDefault(),
        bodyMeasurementRepository = bodyMeasurementRepository,
        systemLanguageProvider = { Locale.getDefault().language }
    )

    private val latestBodyWeightFlow =
        bodyMeasurementRepository?.observeLatestMeasurement()?.map { it?.weightKg } ?: flowOf(null)

    private val manualDateRefreshTick = MutableStateFlow(0L)
    private val exerciseQuery = MutableStateFlow("")
    private val _navigationEvents = Channel<ProgressNavigationEvent>(Channel.BUFFERED)
    val navigationEvents: Flow<ProgressNavigationEvent> = _navigationEvents.receiveAsFlow()

    fun refreshForCurrentDate() {
        manualDateRefreshTick.update { it + 1L }
    }

    fun onExerciseQueryChanged(query: String) {
        exerciseQuery.value = query
    }

    fun onExerciseClick(exerciseId: String) {
        _navigationEvents.trySend(ProgressNavigationEvent.OpenExerciseDetail(exerciseId))
    }

    val uiState: StateFlow<ProgressUiState> =
        combine(
            settingsRepository.observeSettings(),
            latestBodyWeightFlow,
            localDateBoundaryTickerFlow(clock, zoneId),
            manualDateRefreshTick
        ) { settings, latestBodyWeightKg, _, _ ->
            settings to latestBodyWeightKg
        }.flatMapLatest { (settings, latestBodyWeightKg) ->
            val nowMillis = clock.millis()
            val since12Weeks =
                ProgressCalculations.rollingWeeksStartMillis(
                    nowMillis = nowMillis,
                    firstDayOfWeek = settings.firstDayOfWeek,
                    weeksCount = ProgressCalculations.WEEKLY_VOLUME_WEEKS,
                    zoneId = zoneId
                )
            val since5Weeks =
                ProgressCalculations.rollingWeeksStartMillis(
                    nowMillis = nowMillis,
                    firstDayOfWeek = settings.firstDayOfWeek,
                    weeksCount = ProgressCalculations.MUSCLE_COMPARISON_PREVIOUS_WEEKS + 1,
                    zoneId = zoneId
                )

            combine(
                workoutRepository.observeCompletedWorkoutAggregatesSince(since12Weeks, latestBodyWeightKg),
                workoutRepository.observeMuscleSetAggregatesSince(since5Weeks),
                workoutRepository.observeMuscleLastTrained(),
                workoutRepository.observeCompletedExerciseSets()
            ) { workoutAggregates, muscleSetAggregates, muscleLastTrained, completedExerciseSets ->
                val currentNow = clock.millis()
                val effectiveClock = Clock.fixed(Instant.ofEpochMilli(currentNow), zoneId)
                val isSpanish = resolveIsSpanish(settings.language, systemLanguageProvider())
                val fullWeeklySeries =
                    ProgressCalculations.computeWeeklyVolumeSeries(
                        sessions = workoutAggregates,
                        nowMillis = currentNow,
                        firstDayOfWeek = settings.firstDayOfWeek,
                        weeksCount = ProgressCalculations.WEEKLY_VOLUME_WEEKS,
                        zoneId = zoneId
                    )
                val summary =
                    ProgressCalculations.computeProgressSummaryStats(
                        weeklySeries = fullWeeklySeries,
                        sessions = workoutAggregates
                    )
                val trimmedWeeklySeries = ProgressCalculations.trimLeadingEmptyWeeks(fullWeeklySeries)
                val muscleComparison =
                    ProgressCalculations.computeMuscleVolumeComparison(
                        rows = muscleSetAggregates,
                        nowMillis = currentNow,
                        firstDayOfWeek = settings.firstDayOfWeek,
                        zoneId = zoneId
                    )
                val recovery =
                    ProgressCalculations.computeMuscleRecovery(
                        rows = muscleLastTrained,
                        nowMillis = currentNow,
                        zoneId = zoneId
                    )
                val exerciseSummaries =
                    ProgressCalculations.computeExerciseProgressSummaries(
                        rows = completedExerciseSets,
                        clock = effectiveClock,
                        isSpanish = isSpanish
                    )

                ProgressBaseState(
                    weightUnit = settings.weightUnit,
                    isSpanish = isSpanish,
                    summaryStats = summary,
                    weeklyVolume = trimmedWeeklySeries,
                    muscleVolumeComparison = muscleComparison,
                    muscleRecovery = recovery,
                    allExercises = exerciseSummaries
                )
            }
        }.combine(exerciseQuery) { base, query ->
            ProgressUiState(
                isLoaded = true,
                weightUnit = base.weightUnit,
                isSpanish = base.isSpanish,
                summaryStats = base.summaryStats,
                weeklyVolume = base.weeklyVolume,
                muscleVolumeComparison = base.muscleVolumeComparison,
                muscleRecovery = base.muscleRecovery,
                exerciseQuery = query,
                exercises =
                    ProgressCalculations.filterExerciseProgressSummaries(
                        summaries = base.allExercises,
                        query = query,
                        isSpanish = base.isSpanish
                    ),
                totalExercisesCount = base.allExercises.size
            )
        }.catch {
            emit(ProgressUiState(isLoaded = true, hasError = true))
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = ProgressUiState()
        )
}
