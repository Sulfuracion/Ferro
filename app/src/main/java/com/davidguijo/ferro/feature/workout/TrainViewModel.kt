package com.davidguijo.ferro.feature.workout

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.davidguijo.ferro.core.domain.computeWeeklyStreak
import com.davidguijo.ferro.core.domain.localDateBoundaryTickerFlow
import com.davidguijo.ferro.core.domain.localizedName
import com.davidguijo.ferro.core.domain.model.Exercise
import com.davidguijo.ferro.core.domain.model.RoutineWithExercises
import com.davidguijo.ferro.core.domain.repository.ExerciseRepository
import com.davidguijo.ferro.core.domain.repository.RoutineRepository
import com.davidguijo.ferro.core.domain.repository.SettingsRepository
import com.davidguijo.ferro.core.domain.repository.WorkoutRepository
import com.davidguijo.ferro.core.domain.resolveIsSpanish
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Clock
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TrainRoutineItemUi(
    val id: String,
    val name: String,
    val exerciseCount: Int,
    val totalSetCount: Int,
    val exerciseNamesSummary: String
)

sealed interface TrainStartRequest {
    data class Empty(val defaultName: String) : TrainStartRequest

    data class FromRoutine(val routineId: String) : TrainStartRequest
}

data class TrainUiState(
    val routines: List<TrainRoutineItemUi> = emptyList(),
    val consecutiveWeeks: Int = 0,
    val workoutsThisWeek: Int = 0,
    val activeWorkoutName: String? = null,
    val pendingConflict: TrainStartRequest? = null,
    val shouldOpenActiveWorkout: Boolean = false,
    val hasError: Boolean = false
)

@HiltViewModel
class TrainViewModel
internal constructor(
    routineRepository: RoutineRepository,
    exerciseRepository: ExerciseRepository,
    settingsRepository: SettingsRepository,
    workoutRepository: WorkoutRepository,
    private val activeWorkoutManager: ActiveWorkoutManager,
    private val clock: Clock,
    private val zoneId: ZoneId,
    private val systemLanguageProvider: () -> String
) : ViewModel() {
    @Inject
    constructor(
        routineRepository: RoutineRepository,
        exerciseRepository: ExerciseRepository,
        settingsRepository: SettingsRepository,
        workoutRepository: WorkoutRepository,
        activeWorkoutManager: ActiveWorkoutManager,
        clock: Clock
    ) : this(
        routineRepository = routineRepository,
        exerciseRepository = exerciseRepository,
        settingsRepository = settingsRepository,
        workoutRepository = workoutRepository,
        activeWorkoutManager = activeWorkoutManager,
        clock = clock,
        zoneId = ZoneId.systemDefault(),
        systemLanguageProvider = { Locale.getDefault().language }
    )

    private val localOverlay = MutableStateFlow(LocalOverlay())
    private val manualDateRefreshTick = MutableStateFlow(0L)

    init {
        viewModelScope.launch {
            runCatching { activeWorkoutManager.restoreIfNeeded() }
        }
    }

    fun refreshForCurrentDate() {
        manualDateRefreshTick.update { it + 1L }
    }

    val uiState: StateFlow<TrainUiState> =
        combine(
            combine(
                routineRepository.observeAllRoutinesWithExercises(),
                exerciseRepository.observeAllExercises(),
                settingsRepository.observeSettings(),
                workoutRepository.observeCompletedWorkouts()
            ) { routines, exercises, settings, completedWorkouts ->
                TrainDataBundle(routines, exercises, settings, completedWorkouts)
            },
            activeWorkoutManager.state,
            localOverlay,
            localDateBoundaryTickerFlow(clock, zoneId),
            manualDateRefreshTick
        ) { bundle, activeSession, overlay, _, _ ->
            val isSpanish = resolveIsSpanish(bundle.settings.language, systemLanguageProvider())
            val exercisesById = bundle.exercises.associateBy { it.id }
            val routineItems =
                bundle.routines
                    .sortedWith(
                        compareBy<RoutineWithExercises> { it.routine.position }
                            .thenBy { it.routine.name.lowercase() }
                    )
                    .map { rwe ->
                        rwe.toTrainRoutineItem(exercisesById, isSpanish)
                    }
            val streak =
                computeWeeklyStreak(
                    completedWorkoutStartMillis = bundle.completedWorkouts.map { it.startedAt },
                    nowMillis = clock.millis(),
                    firstDayOfWeek = bundle.settings.firstDayOfWeek,
                    zoneId = zoneId
                )
            TrainUiState(
                routines = routineItems,
                consecutiveWeeks = streak.consecutiveWeeks,
                workoutsThisWeek = streak.workoutsThisWeek,
                activeWorkoutName = activeSession.workout?.workout?.name,
                pendingConflict = overlay.pendingConflict,
                shouldOpenActiveWorkout = overlay.shouldOpenActiveWorkout,
                hasError = overlay.hasError
            )
        }.catch {
            emit(TrainUiState(hasError = true))
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = TrainUiState()
        )

    fun onStartEmptyWorkoutClick(defaultWorkoutName: String) {
        handleStartRequest(TrainStartRequest.Empty(defaultWorkoutName))
    }

    fun onStartRoutineClick(routineId: String) {
        handleStartRequest(TrainStartRequest.FromRoutine(routineId))
    }

    fun onResumeActiveWorkout() {
        localOverlay.update {
            it.copy(
                pendingConflict = null,
                shouldOpenActiveWorkout = true
            )
        }
    }

    fun onDiscardAndStartPending() {
        val request = localOverlay.value.pendingConflict ?: return
        viewModelScope.launch {
            runCatching {
                startWorkoutFromRequest(request)
            }.onSuccess {
                localOverlay.update {
                    it.copy(
                        pendingConflict = null,
                        shouldOpenActiveWorkout = true,
                        hasError = false
                    )
                }
            }.onFailure {
                localOverlay.update {
                    it.copy(
                        pendingConflict = null,
                        hasError = true
                    )
                }
            }
        }
    }

    fun onDismissConflictDialog() {
        localOverlay.update { it.copy(pendingConflict = null) }
    }

    fun onDismissError() {
        localOverlay.update { it.copy(hasError = false) }
    }

    fun onNavigatedToActiveWorkout() {
        localOverlay.update { it.copy(shouldOpenActiveWorkout = false) }
    }

    private fun handleStartRequest(request: TrainStartRequest) {
        viewModelScope.launch {
            runCatching {
                activeWorkoutManager.restoreIfNeeded()
                if (activeWorkoutManager.hasActiveWorkout()) {
                    localOverlay.update { it.copy(pendingConflict = request, hasError = false) }
                } else {
                    startWorkoutFromRequest(request)
                    localOverlay.update { it.copy(shouldOpenActiveWorkout = true, hasError = false) }
                }
            }.onFailure {
                localOverlay.update { it.copy(hasError = true) }
            }
        }
    }

    private suspend fun startWorkoutFromRequest(request: TrainStartRequest) {
        when (request) {
            is TrainStartRequest.Empty -> activeWorkoutManager.startEmptyWorkout(request.defaultName)
            is TrainStartRequest.FromRoutine -> activeWorkoutManager.startFromRoutine(request.routineId)
        }
    }

    private fun RoutineWithExercises.toTrainRoutineItem(
        exercisesById: Map<String, Exercise>,
        isSpanish: Boolean
    ): TrainRoutineItemUi = TrainRoutineItemUi(
        id = routine.id,
        name = routine.name,
        exerciseCount = exercises.size,
        totalSetCount = exercises.sumOf { it.sets.size },
        exerciseNamesSummary =
            exercises
                .mapNotNull { ex -> exercisesById[ex.routineExercise.exerciseId]?.localizedName(isSpanish) }
                .joinToString(" · ")
    )

    private data class LocalOverlay(
        val pendingConflict: TrainStartRequest? = null,
        val shouldOpenActiveWorkout: Boolean = false,
        val hasError: Boolean = false
    )

    private data class TrainDataBundle(
        val routines: List<RoutineWithExercises>,
        val exercises: List<Exercise>,
        val settings: com.davidguijo.ferro.core.domain.model.Settings,
        val completedWorkouts: List<com.davidguijo.ferro.core.domain.model.Workout>
    )
}
