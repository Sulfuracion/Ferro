# Ferro — Documento de Contexto Maestro para IA (Arquitectura, Reglas y Generación de Prompts)

Este documento concentra todo el contexto técnico, funcional, visual y normativo del repositorio **Ferro** para que una IA pueda:

1. Evaluar nuevas ideas de producto (*features*) frente a la arquitectura y especificación reales.
2. Detectar qué capas, archivos, migraciones, permisos, traducciones y pruebas se ven afectados.
3. Redactar **prompts autocontenidos, precisos y listos para ejecutar** por un agente de programación sin violar ninguna regla del proyecto.

---

## 1. Cómo usar este documento con una IA

### Rol recomendado para la IA
Cuando compartas este documento con una IA al inicio de una sesión, indícale que actúe como **Arquitecta Android / de Producto para Ferro**:
- Primero debe contrastar la idea con la sección *Estado real actual* y *Fuera de la v1* (para no re-implementar algo que ya existe ni romper decisiones cerradas).
- Después debe desglosar el impacto por capas (`docs/SPEC.md` → `core.domain` → `core.data` / Room / Backup → `core.designsystem` → `feature.*` / `navigation` → `res/values*` → tests).
- Finalmente debe generar uno o varios **prompts incrementales** siguiendo la plantilla de la sección 10.

### Fuentes de verdad del repositorio
Si la IA trabaja con acceso directo al repositorio, debe consultar además estos archivos:
- `AGENTS.md`: reglas obligatorias de trabajo y verificación.
- `docs/SPEC.md`: especificación funcional y de arquitectura (fuente de verdad del producto).
- `docs/design/README.md`, `docs/design/tokens.json`, `docs/design/api/tokens.md`: guía de diseño, voz y tokens oficiales.
- `docs/AUDIT.md`: auditoría técnica histórica (todos los hallazgos A1, M1, M2, M4, M5, M6, B1, B2 están resueltos; M3 se mantiene por decisión explícita de producto).

> **Aviso importante (inconsistencias menores del repo):**
> - `AGENTS.md` y `README.md` mencionan `docs/design/DESIGN.md`, pero ese archivo **no existe**; la guía real es `docs/design/README.md`.
> - `README.md` contiene una sección *Roadmap / Planned Features* y versiones de SDK/JDK desactualizadas respecto al código real. Para el estado real y versiones, manda este documento junto con `docs/SPEC.md`, `gradle/libs.versions.toml` y `app/build.gradle.kts`.

---

## 2. Visión del producto y estado real actual

**Ferro** es una app nativa Android de registro de entrenamientos de fuerza, **offline-first** y centrada en la privacidad: todos los datos viven en el dispositivo, sin cuentas, sin nube, sin telemetría ni muros de pago.

- **Idiomas:** español (`res/values/strings.xml`) e inglés (`res/values-en/strings.xml`), por defecto el del sistema, con selector por app (`locales_config.xml` + `AppCompatDelegate.setApplicationLocales`).
- **Unidades:** peso guardado **siempre en kg** y longitudes corporales **siempre en cm** en base de datos; conversión y formateo solo en `core.domain/Units.kt` (`kg`/`lb` y `cm`/`in`).
- **Tema:** claro y oscuro según el sistema, con selector manual (`SYSTEM`, `LIGHT`, `DARK`) y estética industrial limpia (*charcoal/slate* + acento *brasa*).

### Qué ya está implementado en la v1 (NO volver a pedirlo desde cero)

- **Biblioteca de ejercicios (`feature.exercises`):**
  - ~120 ejercicios semilla bilingües (`ExerciseSeeder`) con músculo principal, músculos secundarios, equipo, tipo de registro e instrucciones breves.
  - Búsqueda instantánea normalizada (sin tildes ni mayúsculas), filtros por `Muscle` y `Equipment`, creación/edición de ejercicios personalizados y archivado.
  - Detalle de ejercicio (`ExerciseDetailScreen`) con instrucciones, historial de sesiones, récords personales y gráficas/rep-maxes.
- **6 tipos de registro (`TrackingType`):**
  - `WEIGHT_REPS` (peso + reps)
  - `BODYWEIGHT_REPS` (peso corporal + reps)
  - `WEIGHTED_BODYWEIGHT` (peso corporal lastrado)
  - `ASSISTED_BODYWEIGHT` (peso corporal asistido)
  - `DURATION` (duración)
  - `DISTANCE_DURATION` (distancia + duración)
- **Rutinas (`feature.routines`):**
  - Carpetas (`RoutineFolder`), crear/editar/duplicar (transaccional)/borrar rutinas.
  - Reordenación de ejercicios, agrupación y desagrupación de superseries (`supersetGroup`), notas por rutina y por ejercicio, descanso configurable por ejercicio y series objetivo (`targetWeightKg`, `targetRepsMin`..`targetRepsMax`, `targetDurationS`, `targetDistanceM`).
  - 4 plantillas predefinidas en `RoutineTemplateCatalog`: Full Body 3 días, Torso/Pierna 4 días, Push/Pull/Legs 6 días y Fuerza 5×5.
- **Entreno activo (`feature.workout`):**
  - Iniciar vacío o desde una rutina.
  - Añadir, quitar, reordenar y reemplazar ejercicios; añadir/quitar/marcar series; tipos de serie `WARMUP` (W), `NORMAL`, `FAILURE` (F), `DROP` (D); peso, reps, duración, distancia y RPE opcional.
  - Columna «Anterior» con lo realizado en la última sesión completada del ejercicio.
  - **Guardado inmediato en cada cambio** mediante cola coalescente protegida por `saveMutex` en `ActiveWorkoutManager` (sin debounce que pierda ediciones ante muerte del proceso).
  - Cronómetro de sesión, pantalla encendida, minimización a `ActiveWorkoutMiniBar` sobre la barra inferior y reanudación.
  - Resumen al terminar (`WorkoutSummaryScreen`) con comparación frente a la última sesión de la rutina, opción de actualizar valores de la rutina si cambiaron, celebración de récords y descarte con confirmación.
- **Temporizador de descanso en segundo plano y pantalla apagada (`feature.workout.service`):**
  - `ActiveWorkoutService` (`foregroundServiceType="specialUse"`, `START_STICKY`) con notificación persistente en curso (cronómetro de sesión y cuenta atrás de descanso con acciones `+15 s` y `Saltar`).
  - `AlarmManager` (`RTC_WAKEUP`) + `RestTimerAlarmReceiver` usando `setExactAndAllowWhileIdle` (o degradación segura a `setAndAllowWhileIdle` si falta `SCHEDULE_EXACT_ALARM`).
  - `RestTimerAlertNotifier` con vibración directa vía `VibratorManager`/`Vibrator` (`USAGE_ALARM`) y canales `ferro_rest_finished_sound` / `ferro_rest_finished_silent`.
  - Estado persistido en `DataStoreActiveRestTimerStore` para sobrevivir a la muerte del proceso.
- **Récords personales (`Records.kt`, `PersonalRecordRepository`):**
  - `MAX_WEIGHT`, `ESTIMATED_1RM` (fórmula de Epley limitada a **1–12 repeticiones** por decisión explícita de producto), `BEST_SET_VOLUME` (peso × reps) y `MAX_REPS_AT_WEIGHT`.
  - Las series `WARMUP` no cuentan.
  - Guardado atómico del entreno completado + récords en una única transacción de Room (`saveCompletedWorkoutAndRecords`) y recálculo desde cero al editar o borrar sesiones pasadas (`recalculateRecords`).
- **Historial y calendario (`feature.history`):**
  - Lista paginada con Paging 3 (`room3-paging`), detalle de sesión (`SessionDetailScreen`) editable y borrable, repetir sesión y guardar sesión como rutina.
  - Calendario mensual (`CalendarScreen`) y racha semanal (`computeWeeklyStreak`) respetando el primer día de la semana configurado.
- **Progreso y analítica (`feature.progress`):**
  - Gráficas con Vico (`FerroLineChart`, `FerroColumnChart`) por ejercicio (`ESTIMATED_1RM`, `MAX_WEIGHT`, `BEST_SET_VOLUME`, `SESSION_VOLUME`) y rango (`ONE_MONTH`, `THREE_MONTHS`, `ONE_YEAR`, `ALL`).
  - Rep maxes (1..12 reps), volumen semanal, series por grupo muscular (músculo principal = `1,0`, cada secundario = `0,5`) comparadas frente a la media de las 4 semanas previas, y recuperación por grupo muscular (`RECENT`, `RECOVERING_48_72H`, `READY`).
  - Refresco automático al cruzar medianoche (`localDateBoundaryTickerFlow`) y al volver a primer plano (`ON_RESUME`).
- **Medidas corporales y fotos (`feature.body`):**
  - Peso, % grasa, cuello, pecho, cintura, caderas, brazo I/D, muslo I/D, gemelo y notas; cálculo de último valor y delta frente al anterior.
  - Gráficas por medida y rango temporal.
  - Fotos de progreso copiadas a almacenamiento privado (`filesDir/photos` vía `ProgressPhotoStorage`), con pose (`front`, `side`, `back`), galería agrupada por fecha y comparador lado a lado.
  - El último peso corporal registrado se usa en el cálculo de volumen semanal para ejercicios de peso corporal lastrado y asistido.
- **Perfil, Ajustes, Onboarding y Acerca de (`feature.settings`):**
  - Idioma, unidad de peso (`KG`/`LB`), tema (`SYSTEM`/`LIGHT`/`DARK`), descanso por defecto (`15`–`600` s, defecto `90` s), inicio de semana, sonido y vibración del temporizador.
  - Flujo de bienvenida (`OnboardingScreen`) y pantalla Acerca de (`AboutScreen`).
- **Copia de seguridad (`feature.backup`):**
  - Exportación e importación JSON de datos estructurados (`REPLACE_ALL` o `MERGE_BY_ID`), con vista previa validada y copia automática de seguridad previa en `filesDir/backups`.
  - Excluye archivos multimedia de `filesDir/photos` y sanea referencias huérfanas al importar.
  - Exportación CSV de series completadas de sesiones completadas.

### Fuera de la v1 (espacio natural para nuevas features v2+)
Según `docs/SPEC.md`, quedaron fuera de la v1: cuentas, nube/sincronización, red social, Health Connect, Wear OS y widgets. También son extensiones naturales: copias multimedia/cifradas, nuevas métricas o analíticas, calculadora de discos, temporizadores avanzados/EMOM/AMRAP, plantillas adicionales, etc., siempre que respeten el principio **offline-first** (o que el usuario apruebe explícitamente cambiar la SPEC si algo introduce red/servicios externos).

---

## 3. Reglas inviolables del proyecto (Guardrails)

Todo prompt generado para implementar o modificar algo en Ferro **debe exigir explícitamente** el cumplimiento de estas reglas:

1. **Alineación previa con `docs/SPEC.md` y `docs/design/README.md`:**
   - Si una nueva feature añade o cambia comportamiento de producto, rutas, fórmulas o almacenamiento, el prompt debe indicar que se actualice `docs/SPEC.md` en la misma tarea.
   - Si contradice una regla existente de la SPEC (ej. introducir nube, cambiar la regla 1–12 reps de Epley), hay que confirmarlo primero con el usuario.
2. **Arquitectura MVVM + Flujo Unidireccional (UDF) estricta:**
   - Cada pantalla tiene un `@HiltViewModel` que expone un `StateFlow<UiState>` inmutable y recibe eventos/acciones.
   - Los `@Composable` **no contienen lógica de negocio ni conocen la base de datos**.
   - Solo corrutinas y `Flow` (`StateFlow`, `SharedFlow`); prohibido `LiveData` o `RxJava`.
3. **Aislamiento de capas:**
   - Los DAO (`*Dao`) son `internal` y **no salen de `core.data`**.
   - Las features y el dominio solo acceden a los datos a través de las interfaces de repositorio en `core.domain.repository`.
   - Toda lógica de cálculo pura vive en `core.domain` con tests unitarios.
4. **Inyección de tiempo y determinismo:**
   - IDs UUID como `String` (`UUID.randomUUID().toString()`).
   - Fechas como epoch en milisegundos (`Long`, UTC); `java.time` (`Instant`, `LocalDate`, `ZoneId`, `DayOfWeek`) solo para cálculo de calendarios/límites y visualización.
   - Inyectar `java.time.Clock` (`DataModule.provideClock()`) para poder testear cualquier cálculo temporal.
5. **Unidades canónicas:**
   - Pesos en `kg` y longitudes corporales en `cm` en base de datos y dominio.
   - Conversión, redondeo, parseo y formateo únicamente mediante `Units` (`core.domain/Units.kt`).
6. **Cero texto literal en código (bilingüe estricto):**
   - Todo texto visible al usuario va en `app/src/main/res/values/strings.xml` (español) y `app/src/main/res/values-en/strings.xml` (inglés), usando `<plurals>` donde corresponda.
   - Android Lint tiene `abortOnError = true`, `warningsAsErrors = true` y `MissingTranslation` + `HardcodedText` como errores fatales: olvidar una traducción rompe `./gradlew check`.
7. **Sistema de diseño exclusivo (`FerroTheme`):**
   - Prohibidos colores, tipografías o dimensiones literales (`.dp`, `.sp`, `Color(0x...)`) en pantallas y componentes de feature; todo sale de `FerroTheme.colors`, `FerroTheme.typography`, `FerroTheme.spacing`, `FerroTheme.radius`, `FerroTheme.sizes`, `FerroTheme.elevation`.
   - `brasa` solo para la acción principal (máximo una por pantalla), serie completada, progreso del descanso y récords. Texto/iconos sobre `brasa` siempre en `onBrasa` (nunca blanco).
8. **Estilo Kotlin y formato (`ktlint`):**
   - Kotlin idiomático; **prohibido `!!`** salvo caso excepcional justificado.
   - Cumplir `.editorconfig`: `ktlint_code_style = android_studio`, 4 espacios, fin de línea `LF`, `max_line_length = 120`, salto de línea final.
9. **Migraciones de Room 3 y coherencia de Backup:**
   - Todo cambio de esquema de `FerroDatabase` obliga a:
     1. Incrementar `FerroDatabase.SCHEMA_VERSION`.
     2. Añadir la `Migration(old, new)` en `FerroDatabaseMigrations.ALL` (**nunca** `fallbackToDestructiveMigration`).
     3. Generar/comprobar el JSON de esquema en `app/schemas/com.davidguijo.ferro.core.data.local.FerroDatabase/`.
     4. Añadir prueba en `FerroDatabaseMigrationTest`.
     5. Actualizar `BackupModels.kt`, `FerroBackupJsonCodec.kt` (incluyendo migración desde versiones anteriores del JSON), `BackupDao.kt` y `RoomBackupRepository.kt`.
10. **APIs oficiales y dependencias:**
    - Consultar `developer.android.com` para APIs y versiones; no inventar APIs.
    - No añadir dependencias a `gradle/libs.versions.toml` / `app/build.gradle.kts` sin justificación explícita.
11. **Puerta de cierre obligatoria:**
    - Toda tarea termina con `./gradlew check assembleDebug` (en Windows PowerShell: `.\gradlew.bat check assembleDebug`) en verde y un resumen de archivos cambiados + cómo probarlo.

---

## 4. Stack técnico, versiones y AndroidManifest

### Configuración Gradle del módulo `:app`
- `namespace` y `applicationId`: `com.davidguijo.ferro`
- `versionCode`: `1` | `versionName`: `"0.1.0"`
- `minSdk`: `26` | `compileSdk`: `37.2` (`release(37) { minorApiLevel = 2 }`) | `targetSdk`: `37`
- `jvmToolchain`: Java `21`
- `release`: `isMinifyEnabled = true`, `isShrinkResources = true` (R8)
- `lint`: `abortOnError = true`, `warningsAsErrors = true`, `checkDependencies = true`, errores `MissingTranslation` y `HardcodedText`; desactivados `GradleDependency`, `NewerVersionAvailable`, `AndroidGradlePluginVersion`, `ModifierParameter` (este último por un NPE interno de Compose Lint en `ProfileScreen`).
- `ktlint`: versión `1.8.0` con `android.set(true)`.

### Versiones exactas (`gradle/libs.versions.toml`)
> Nota: AGP `9.2.1` incluye soporte Kotlin integrado (`2.4.21`); **no** se aplica el plugin `org.jetbrains.kotlin.android`. Room usa el artefacto **Room 3** (`androidx.room3`).

| Librería / Plugin | Versión | Notas clave |
| --- | --- | --- |
| AGP / Kotlin | `9.2.1` / `2.4.21` | `kotlin-compose`, `kotlin-serialization` |
| KSP | `2.3.14` | Usado por Hilt y Room 3 |
| Compose BOM | `2026.11.01` | Material 3, UI, Tooling, Test |
| Core KTX / Splashscreen / AppCompat | `1.19.1` / `1.2.0` / `1.8.0` | `AppCompatActivity` para `locales_config` en Android 8–12 |
| Activity Compose / Lifecycle | `1.13.0` / `2.11.1` | `collectAsStateWithLifecycle` |
| Navigation Compose | `2.10.2` | Rutas tipadas `@Serializable` |
| Hilt / Hilt AndroidX | `2.60.1` / `1.4.0` | `androidx-hilt-lifecycle-viewmodel-compose` |
| Room 3 (`androidx.room3`) | `3.0.3` | `room3-runtime`, `room3-compiler`, `room3-paging`, `room3-testing` |
| DataStore Preferences | `1.3.0` | Ajustes y estado de temporizador activo |
| Paging 3 | `3.5.3` | Historial paginado |
| Coroutines / Serialization JSON | `1.11.0` / `1.13.0` | — |
| Vico / Coil 3 | `3.3.1` / `3.6.3` | `vico-compose-m3`, `coil-compose` |
| Tests | JUnit `4.13.2`, Robolectric `4.18.1`, Turbine `1.2.1`, Espresso `3.7.0` | Tests DAO en JVM con Robolectric + `AndroidSQLiteDriver` |

### Permisos y componentes en `AndroidManifest.xml`
- **Permisos declarados:** `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `SCHEDULE_EXACT_ALARM`, `VIBRATE`.
- **Componentes:**
  - `FerroApplication` (`@HiltAndroidApp`): crea canales de notificación, siembra ejercicios (`ExerciseSeeder`) y restaura entreno activo (`ActiveWorkoutManager.restoreIfNeeded()`).
  - `MainActivity` (`AppCompatActivity`, single-Activity, `enableEdgeToEdge()`, `installSplashScreen()`, `windowSoftInputMode="adjustResize"`): restaura y sincroniza notificación en `onStart()`, vacía cola de escritura en `onStop()`.
  - `AppLocalesMetadataHolderService` (`autoStoreLocales=true`).
  - `ActiveWorkoutService` (`exported="false"`, `foregroundServiceType="specialUse"`, con `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" ... />`).
  - `RestTimerAlarmReceiver` (`exported="false"`).
  - `FileProvider` (`${applicationId}.fileprovider`, rutas en `res/xml/file_paths.xml`).

---

## 5. Arquitectura, paquetes, DI y mapa de navegación

Todos los fuentes viven bajo `app/src/main/java/com/davidguijo/ferro/`:

| Paquete | Responsabilidad |
| --- | --- |
| `(raíz)` | `FerroApplication`, `MainActivity`, `MainViewModel` |
| `core.designsystem` | `theme/` (`FerroTheme`, colores, tipografía, espaciado, radios, tamaños, elevación, motion) y `component/` (componentes reutilizables) |
| `core.domain` | `model/` (modelos puros y enums), `repository/` (interfaces), y 11 archivos de funciones puras de cálculo |
| `core.data` | `local/` (`FerroDatabase`, `FerroDatabaseMigrations`, `FerroTypeConverters`, `dao/`, `entity/`, `relation/`), `mapper/`, `repository/`, `backup/`, `seed/`, `storage/`, `di/` |
| `navigation` | `FerroNavHost` y barra inferior (`TopLevelTab`) |
| `feature.workout` | `TrainScreen`, `ActiveWorkoutScreen`, `ActiveWorkoutManager`, `ActiveWorkoutMiniBar`, `WorkoutSummaryScreen`, `service/` |
| `feature.routines` | `RoutinesScreen`, `RoutineEditorScreen`, `RoutineUiFormatting` |
| `feature.exercises` | `ExerciseLibraryScreen`, `ExerciseDetailScreen`, `ExerciseEditorSheet`, `ExerciseLabelMappers` |
| `feature.history` | `HistoryScreen`, `SessionDetailScreen`, `CalendarScreen` |
| `feature.progress` | `ProgressScreen` |
| `feature.body` | `BodyMeasurementsScreen`, `BodyMeasurementFormSheet` |
| `feature.settings` | `ProfileScreen`, `SettingsScreen`, `OnboardingScreen`, `AboutScreen`, `AppLocaleController` |
| `feature.backup` | `BackupScreen` |

### Inyección de dependencias (Hilt `SingletonComponent`)
- `DataModule`: provee `FerroDatabase` (`AndroidSQLiteDriver` + `FerroDatabaseMigrations.ALL`), los 6 DAOs `internal` (`ExerciseDao`, `RoutineDao`, `WorkoutDao`, `PersonalRecordDao`, `BodyMeasurementDao`, `BackupDao`), `DataStore<Preferences>` (`"user_preferences"`), `Clock` (`Clock.systemUTC()`), y `@ApplicationScope CoroutineScope` (`SupervisorJob() + Dispatchers.IO`).
- `RepositoryModule`: enlaza las 8 interfaces de `core.domain.repository` con sus implementaciones en `core.data.repository`.
- `WorkoutModule`: enlaza `WorkoutNotificationController` con `AndroidWorkoutNotificationController`.

### Mapa completo de rutas (`@Serializable`, 17 destinos en `FerroNavHost.kt`)

| Ruta | Paquete | Barra inferior | Parámetros | Pantalla / Notas |
| --- | --- | --- | --- | --- |
| `OnboardingRoute` | `feature.settings` | No | — | Bienvenida inicial si `onboardingCompleted == false` |
| `TrainRoute` | `feature.workout` | Sí (Tab 1) | — | Entrenar (`startDestination` normal) |
| `RoutinesRoute` | `feature.routines` | Sí (Tab 2) | — | Rutinas y plantillas |
| `ProgressRoute` | `feature.progress` | Sí (Tab 3) | — | Progreso y analíticas |
| `ProfileRoute` | `feature.settings` | Sí (Tab 4) | — | Perfil y accesos secundarios |
| `ActiveWorkoutRoute` | `feature.workout` | No | `routineId: String? = null` | Entreno activo; recibe ejercicios elegidos vía `SavedStateHandle` |
| `WorkoutSummaryRoute` | `feature.workout` | No | `workoutId: String` | Resumen tras finalizar entreno |
| `RoutineEditorRoute` | `feature.routines` | No | `routineId: String? = null` | Crear/editar rutina; recibe ejercicios vía `SavedStateHandle` |
| `ExerciseLibraryRoute` | `feature.exercises` | No | `selectionMode: ExerciseSelectionMode = NONE` | Modos `NONE`, `SINGLE`, `MULTIPLE`; devuelve IDs en `previousBackStackEntry.savedStateHandle[ExerciseLibraryResult.SELECTED_EXERCISE_IDS_KEY]` |
| `ExerciseDetailRoute` | `feature.exercises` | No | `exerciseId: String` | Detalle, historial, récords y gráficas del ejercicio |
| `HistoryRoute` | `feature.history` | No | — | Historial paginado de sesiones |
| `SessionDetailRoute` | `feature.history` | No | `workoutId: String` | Detalle/edición/borrado de una sesión pasada |
| `CalendarRoute` | `feature.history` | No | — | Calendario mensual |
| `BodyMeasurementsRoute` | `feature.body` | No | — | Medidas corporales y galería/comparador de fotos |
| `BackupRoute` | `feature.backup` | No | — | Exportar/importar JSON y exportar CSV |
| `SettingsRoute` | `feature.settings` | No | — | Ajustes de idioma, unidades, tema, descanso y avisos |
| `AboutRoute` | `feature.settings` | No | — | Información de la app y marca Ferro |

**Notas de navegación:**
- Las 4 pestañas (`TopLevelTab`: `TRAIN`, `ROUTINES`, `PROGRESS`, `PROFILE`) conservan pila y scroll con `saveState = true` y `restoreState = true`.
- `ActiveWorkoutMiniBar` se muestra sobre la barra inferior cuando `showBottomBar && miniBarState != null`.
- Abrir la notificación persistente del servicio emite `openActiveWorkoutSignal` desde `MainActivity`/`MainViewModel` hacia `FerroNavHost`.

---

## 6. Persistencia, esquema de datos y repositorios

### Base de datos Room 3 (`FerroDatabase`, `ferro.db`, `SCHEMA_VERSION = 1`)
Usa `@ColumnTypeConverters(FerroTypeConverters::class)` y `@DaoReturnTypeConverters(PagingSourceDaoReturnTypeConverter::class)`.

| Tabla | Entity | Clave / Relaciones y campos principales |
| --- | --- | --- |
| `exercises` | `ExerciseEntity` | `id`, `nameEs`, `nameEn`, `primaryMuscle`, `secondaryMuscles`, `equipment`, `trackingType`, `instructionsEs`, `instructionsEn`, `isCustom`, `archived`, `createdAt`, `updatedAt` |
| `routine_folders` | `RoutineFolderEntity` | `id`, `name`, `position`, `createdAt`, `updatedAt` |
| `routines` | `RoutineEntity` | `id`, `folderId` (FK `SET_NULL`), `name`, `notes`, `position`, `createdAt`, `updatedAt` |
| `routine_exercises` | `RoutineExerciseEntity` | `id`, `routineId` (`CASCADE`), `exerciseId` (`RESTRICT`), `position`, `supersetGroup`, `restSeconds`, `notes`, `createdAt`, `updatedAt` |
| `routine_sets` | `RoutineSetEntity` | `id`, `routineExerciseId` (`CASCADE`), `position`, `setType`, `targetWeightKg`, `targetRepsMin`, `targetRepsMax`, `targetDurationS`, `targetDistanceM`, `createdAt`, `updatedAt` |
| `workouts` | `WorkoutEntity` | `id`, `name`, `routineId` (`SET_NULL`), `startedAt`, `endedAt`, `notes`, `status`, `createdAt`, `updatedAt` |
| `workout_exercises` | `WorkoutExerciseEntity` | `id`, `workoutId` (`CASCADE`), `exerciseId` (`RESTRICT`), `position`, `supersetGroup`, `restSeconds`, `notes`, `createdAt`, `updatedAt` |
| `workout_sets` | `WorkoutSetEntity` | `id`, `workoutExerciseId` (`CASCADE`), `position`, `setType`, `weightKg`, `reps`, `rpe`, `durationS`, `distanceM`, `completed`, `completedAt`, `createdAt`, `updatedAt` |
| `personal_records` | `PersonalRecordEntity` | `id`, `exerciseId` (`CASCADE`), `recordType`, `value`, `workoutSetId` (`CASCADE`), `achievedAt`, `createdAt`, `updatedAt` |
| `body_measurements` | `BodyMeasurementEntity` | `id`, `measuredAt`, `weightKg`, `bodyFatPct`, `neckCm`, `chestCm`, `waistCm`, `hipsCm`, `armLCm`, `armRCm`, `thighLCm`, `thighRCm`, `calfCm`, `notes`, `createdAt`, `updatedAt` |
| `progress_photos` | `ProgressPhotoEntity` | `id`, `takenAt`, `fileName`, `pose`, `measurementId` (`SET_NULL`), `createdAt`, `updatedAt` |

### Enums existentes en `core.domain`
- `SetType`: `WARMUP`, `NORMAL`, `FAILURE`, `DROP`
- `TrackingType`: `WEIGHT_REPS`, `BODYWEIGHT_REPS`, `WEIGHTED_BODYWEIGHT`, `ASSISTED_BODYWEIGHT`, `DURATION`, `DISTANCE_DURATION`
- `Muscle`: `CHEST`, `LATS`, `UPPER_BACK`, `LOWER_BACK`, `TRAPS`, `SHOULDERS`, `BICEPS`, `TRICEPS`, `FOREARMS`, `ABS`, `OBLIQUES`, `QUADS`, `HAMSTRINGS`, `GLUTES`, `CALVES`, `ADDUCTORS`, `ABDUCTORS`, `FULL_BODY`, `CARDIO`
- `Equipment`: `BARBELL`, `DUMBBELL`, `KETTLEBELL`, `MACHINE`, `CABLE`, `BODYWEIGHT`, `BAND`, `PLATE`, `EZ_BAR`, `TRAP_BAR`, `SMITH_MACHINE`, `BENCH`, `PULL_UP_BAR`, `CARDIO_MACHINE`, `OTHER`
- `RecordType`: `MAX_WEIGHT`, `ESTIMATED_1RM`, `BEST_SET_VOLUME`, `MAX_REPS_AT_WEIGHT`
- `WorkoutStatus`: `IN_PROGRESS`, `COMPLETED`, `DISCARDED`
- `AppLanguage`: `SYSTEM`, `ES`, `EN` | `ThemeMode`: `SYSTEM`, `LIGHT`, `DARK`
- `WeightUnit`: `KG`, `LB` | `LengthUnit`: `CM`, `IN`
- `ExerciseChartMetric`: `ESTIMATED_1RM`, `MAX_WEIGHT`, `BEST_SET_VOLUME`, `SESSION_VOLUME`
- `ProgressTimeRange`: `ONE_MONTH`, `THREE_MONTHS`, `ONE_YEAR`, `ALL`
- `RecoveryStatus`: `RECENT`, `RECOVERING_48_72H`, `READY`
- `BodyMetric`: `WEIGHT`, `BODY_FAT`, `NECK`, `CHEST`, `WAIST`, `HIPS`, `ARM_L`, `ARM_R`, `THIGH_L`, `THIGH_R`, `CALF`
- `PhotoPose`: `FRONT("front")`, `SIDE("side")`, `BACK("back")`
- `BackupImportMode`: `REPLACE_ALL`, `MERGE_BY_ID` | `BackupFailureReason`: `CORRUPTED_JSON`, `UNSUPPORTED_FUTURE_SCHEMA`, `INVALID_DATA`
- `ExerciseSelectionMode`: `NONE`, `SINGLE`, `MULTIPLE`

### Repositorios (`core.domain.repository` → `core.data.repository`)
1. `ExerciseRepository` → `RoomExerciseRepository`
2. `RoutineRepository` → `RoomRoutineRepository`
3. `WorkoutRepository` → `RoomWorkoutRepository`
4. `PersonalRecordRepository` → `RoomPersonalRecordRepository`
5. `BodyMeasurementRepository` → `RoomBodyMeasurementRepository`
6. `SettingsRepository` → `DataStoreSettingsRepository` (DataStore Preferences; `defaultRestSeconds` 15..600)
7. `ActiveRestTimerStore` → `DataStoreActiveRestTimerStore`
8. `BackupRepository` → `RoomBackupRepository` (apoyado por `FerroBackupJsonCodec`, `BackupDao`, `ProgressPhotoStorage`)

---

## 7. Lógica de dominio pura e invariantes críticos

### Módulos de cálculo en `core.domain`
- `Units.kt`: conversiones exactas (`KG_PER_LB = 0.45359237`, `CM_PER_INCH = 2.54`), redondeo (`0.5 kg` / `1 lb`), parseo tolerante con coma y punto, formateo localizado.
- `Records.kt`: cálculo Epley de 1RM, detección de `BrokenRecord` y evaluación histórica.
- `WorkoutCalculations.kt`: creación de entreno vacío/desde rutina/desde sesión previa, creación de rutina desde entreno, comparación con rutina (`hasWorkoutRoutineValuesChanged`, `applyWorkoutValuesToRoutine`), cálculo de volumen en kg, gestión de superseries y placeholders de objetivos.
- `RestTimer.kt`: estado y progresión del temporizador de descanso (`RestTimerState`).
- `RoutineOrdering.kt`: movimiento de rutinas entre/dentro de carpetas, reordenación de ejercicios y normalización de etiquetas de superserie (`A`, `B`, ...), conversión `RoutineTemplate.toRoutineWithExercises`.
- `ExerciseSearch.kt`: normalización sin diacríticos, localización de nombre/instrucciones (`resolveIsSpanish`), filtrado y agrupación alfabética (`ExerciseLetterGroup`).
- `HistoryCalculations.kt`: agrupación semanal (`WeekWorkoutGroup`) y cálculo de racha (`WeeklyStreakSummary`).
- `ProgressCalculations.kt`: series temporales de ejercicio, resumen semanal, comparativa muscular ponderada y estado de recuperación.
- `BodyMeasurementCalculations.kt`: resúmenes con delta, puntos de gráfica corporal y agrupación de fotos por fecha (`PhotoDateGroup`).
- `BackupCalculations.kt`: generación de vista previa, saneado/validación estructural y generación de CSV.
- `DateBoundaryCalculations.kt`: `millisUntilNextLocalMidnight` y `localDateBoundaryTickerFlow` compatibles con cambios horarios (DST).

### Invariantes que ninguna nueva feature debe romper
1. **Persistencia inmediata en entreno activo:** cada edición confirmada en `ActiveWorkoutManager` pasa por `enqueueImmediateSave` + `saveMutex` (sin debounce que pierda datos si Android mata el proceso).
2. **Finalización atómica de entreno + récords:** al completar un entreno se usa `PersonalRecordRepository.saveCompletedWorkoutAndRecords(...)` (`@Transaction`). Si una feature edita o borra entrenos pasados, debe invocar `recalculateRecords(...)`.
3. **Políticas Android 14+ / Google Play en segundo plano:** mantener `foregroundServiceType="specialUse"` + `START_STICKY` + `AlarmManager` degradable; **prohibido** usar `foregroundServiceType="health"` (no hay sensores biométricos), `shortService` (límite 3 min) o `USE_EXACT_ALARM` (prohibido por Play para apps de entrenamiento).
4. **Reactividad ante cambios de fecha:** cualquier estadística basada en "hoy" o "esta semana" debe suscribirse a `localDateBoundaryTickerFlow` y refrescarse en `Lifecycle.Event.ON_RESUME`.
5. **Reglas matemáticas de dominio vigentes:**
   - 1RM Epley solo se calcula en series válidas de **1 a 12 repeticiones**.
   - Las series `SetType.WARMUP` **no** cuentan para récords personales ni para volumen/series musculares.
   - El volumen de `WEIGHTED_BODYWEIGHT` usa `(pesoCorporal + lastre) × reps` (o `lastre × reps` si no hay peso corporal); el de `ASSISTED_BODYWEIGHT` usa `max(0, pesoCorporal - asistencia) × reps` (0 si no hay peso corporal).
   - Series por grupo muscular: `1.0` al músculo principal, `0.5` a cada secundario.
6. **Coherencia con Backup JSON:** toda nueva tabla, columna persistente o clave de `Settings` debe reflejarse en `BackupSnapshot`, `FerroBackupDocumentDto`, `FerroBackupJsonCodec` (con migración automática desde versiones previas) y `BackupDao`.

---

## 8. Sistema de diseño Ferro (`core.designsystem`) y reglas de UX

### Principios de marca y voz (`docs/design/README.md`)
1. **Los números mandan:** peso, reps y tiempo dominan visualmente (`Barlow Condensed`, `fontFeatureSettings = "tnum"`).
2. **Una mano y con sudor:** ningún control por debajo de `touchMin` (`48.dp`); filas de serie en `rowHeight` (`52.dp`).
3. **La brasa se gana:** `brasa` es solo para la acción principal (máximo 1 por pantalla), serie completada, progreso del descanso y récords. Nunca decora.
4. **Ángulos, no curvas:** radios pequeños (`sm = 4.dp`, `md = 8.dp`, `lg = 12.dp`). Prohibidas las pastillas (*pills*) en la UI.
5. **Oscuro y claro, iguales de buenos:** ambos temas garantizan contraste >= 4.5:1 en texto.
- **Voz:** tono directo de compañero de gimnasio, en *tú*, verbos al principio, sin exclamaciones (salvo el récord), **sin emojis**, sin frases motivacionales vacías. Formatos: `100 kg`, `225 lb`, `102,5` (es) / `102.5` (en), `×` entre peso y reps, `1:30`, `52 min`. Mayúsculas solo en `label` y `display`.

### Tokens disponibles vía `FerroTheme`
- **`FerroTheme.colors`** (`FerroColors`):
  - Superficies y fondo: `bg`, `surface`, `surfaceRaised`.
  - Texto: `ink` (datos/títulos), `inkMuted` (etiquetas, columna Anterior), `inkSubtle` (placeholders, objetivos de rutina).
  - Bordes: `line` (divisores), `lineStrong` (bordes de controles).
  - Marca y acción: `brasa`, `brasaPressed`, `onBrasa` (texto sobre brasa), `brasaText` (texto/iconos naranjas sobre fondo), `brasaSoft` (fondo de serie hecha, récord, chip activo). (`iron` solo para icono/logo de marca).
  - Semánticos: `success`, `warning`, `danger` (siempre acompañado de icono o texto), `setWarmup` (`W`), `setFailure` (`F`), `setDrop` (`D`), `focus`.
  - Nota de superseries: usar acentos neutros (`inkMuted` / `inkSubtle`), **nunca** reciclar colores de tipo de serie ni `brasa`/`success`.
- **`FerroTheme.typography`** (`FerroTypography`):
  - Barlow Condensed: `display` (40sp Bold), `title` (28sp Bold), `numberXl` (48sp SemiBold `tnum`), `number` (20sp SemiBold `tnum`).
  - Barlow: `heading` (18sp SemiBold), `body` (16sp Normal), `bodyStrong` (16sp SemiBold), `caption` (14sp Normal), `label` (12sp SemiBold, `letterSpacing = 0.08.em`).
- **`FerroTheme.spacing`**: `spaceHalf` (2.dp), `space1` (4.dp), `space2` (8.dp), `space3` (12.dp), `space4` (16.dp), `space5` (24.dp), `space6` (32.dp), `space7` (48.dp).
- **`FerroTheme.radius`**: `xs` (2.dp), `sm` (4.dp), `md` (8.dp), `lg` (12.dp).
- **`FerroTheme.sizes`**: `touchMin` (48.dp), `rowHeight` (52.dp), `buttonHeight` (48.dp), `iconSm` (16.dp), `iconMd` (20.dp), `iconLg` (24.dp), `borderThin` (1.dp), `progressBarHeight` (3.dp), `indicatorDot` (4.dp), `setColWidth` (40.dp), `setWeightColWidth` (72.dp), `setRepsColWidth` (56.dp), `setSingleFieldColWidth` (104.dp), `setRpeColWidth` (44.dp), `checkboxVisualSize` (28.dp), `inputFieldWidth` (104.dp), `unitLabelWidth` (28.dp).
- **`FerroTheme.elevation`**: `small` (`0.dp` en oscuro / `2.dp` en claro), `large` (`8.dp`).
- **Flags:** `FerroTheme.isDark`, `FerroTheme.reduceMotion` (y `FerroMotion.kt`: 120 ms / 200 ms / 300 ms).

### Componentes reutilizables (`core.designsystem.component`) y drawables
- **Componentes:** `FerroButton`, `FerroIconButton`, `FerroCard`, `FerroChip`, `FerroDivider`, `FerroListItem`, `FerroBottomSheet`, `ConfirmDialog`, `EmptyState`, `FerroEmptyScaffold`, `FerroLoadingState`, `FerroErrorState`, `FerroErrorBanner`, `NumberField`, `SetTypeBadge`, `FerroLineChart`, `FerroColumnChart`.
- **Iconos Sharp disponibles (`res/drawable/`):** `ic_add`, `ic_arrow_back`, `ic_arrow_downward`, `ic_arrow_upward`, `ic_bar_chart`, `ic_calendar_month`, `ic_check`, `ic_chevron_right`, `ic_content_copy`, `ic_delete`, `ic_edit`, `ic_expand_less`, `ic_expand_more`, `ic_fitness_center`, `ic_folder`, `ic_more_vert`, `ic_person`, `ic_remove`, `ic_swap_horiz`, `ic_timer`, `ic_trophy`.
- **Nota Compose:** evitar `SubcomposeLayout` para decoradores de altura dinámica en tarjetas si puede hacerse con `Modifier.drawBehind` (ver commit `581b943` en `ActiveExerciseCard`).

---

## 9. Testing y puerta de calidad

El repositorio cuenta con **35 archivos de test JVM/Robolectric** (`app/src/test/`) y **2 suites instrumentadas** (`app/src/androidTest/`):
- **Dominio (`core/domain/*Test.kt`):** tests unitarios puros para todos los módulos de cálculo usando `Clock.fixed(...)`.
- **Datos (`core/data/local/*Test.kt`, `RoomRepositoriesTest.kt`, `DataStoreSettingsRepositoryTest.kt`):** tests de DAO en memoria en JVM mediante Robolectric + `TestDatabaseFactory` (`AndroidSQLiteDriver`).
- **Features y ViewModels (`feature/*/*Test.kt`):** tests con `kotlinx-coroutines-test`, `Turbine` y repositorios fake/en memoria; incluye `WorkoutServiceAndAlarmIntegrationTest` (Robolectric).
- **Instrumentados (`androidTest`):** `FerroDatabaseMigrationTest` (migraciones Room) y `WorkoutNotificationAndAlarmInstrumentedTest`.

### Qué tests debe exigir cada prompt
- Si toca `core.domain`: tests unitarios nuevos/actualizados (casos límite, `kg`/`lb`, locales `es`/`en`, fronteras horarias/DST con `Clock.fixed`).
- Si toca `FerroDatabase`: test de migración en `FerroDatabaseMigrationTest` (verificando conservación de datos desde la versión anterior) + test de DAO + test en `BackupRepositoryAndViewModelTest` (export/import y migración desde JSON previo).
- Si toca un ViewModel / Manager: tests con `kotlinx-coroutines-test` y `Turbine`.
- Si añade/edita `androidTest`: verificar también compilación con `./gradlew :app:compileDebugAndroidTestKotlin`.

### Comandos obligatorios de verificación
- Windows PowerShell: `.\gradlew.bat check assembleDebug` (Linux/macOS: `./gradlew check assembleDebug`).
- Ejecuta: `ktlintCheck`, Android Lint (`abortOnError = true`, `warningsAsErrors = true`), unit tests JVM y compilación de debug APK.
- Si falla formato: `.\gradlew.bat ktlintFormat` y re-ejecutar `.\gradlew.bat check assembleDebug`.

---

## 10. Protocolo para la IA: Cómo diseñar features y redactar prompts

### Paso 1 — Validar encaje de producto
Antes de diseñar código, la IA debe comprobar:
1. ¿Ya existe parcial o totalmente en la v1? (Sección 2).
2. ¿Respeta la filosofía *offline-first* y los principios de Ferro (Sección 8)? Si requiere red, permisos sensibles o cambia decisiones de `docs/SPEC.md` (ej. Epley > 12 reps), debe advertirlo y proponer opciones antes de redactar el prompt final.
3. ¿Qué datos guarda y en qué unidad canónica (`kg`, `cm`, epoch `Long` UTC, UUID `String`)?

### Paso 2 — Análisis de impacto por capas (Checklist)
Marca qué toca la feature:
- [ ] `docs/SPEC.md` (si añade pantalla, ruta, métrica, ajuste o entidad).
- [ ] `core.domain.model` y `core.domain/*Calculations.kt` (modelos y funciones puras).
- [ ] `core.domain.repository` + `core.data` (repositorios, mappers, DAOs `internal`).
- [ ] `FerroDatabase` (`SCHEMA_VERSION`, `FerroDatabaseMigrations.ALL`, `app/schemas/`, `FerroDatabaseMigrationTest`).
- [ ] Backup (`BackupModels.kt`, `FerroBackupJsonCodec.kt` + migración desde JSON v1, `BackupDao`, `RoomBackupRepository`).
- [ ] `Settings` / `DataStoreSettingsRepository` (si añade preferencias).
- [ ] `core.designsystem` (solo si falta un token o componente reutilizable; respetar `FerroTheme`).
- [ ] `navigation/FerroNavHost.kt` + `*Route.kt` `@Serializable`.
- [ ] `feature.*` (ViewModel con `StateFlow<UiState>` + pantallas Compose sin lógica de negocio).
- [ ] `res/values/strings.xml` **y** `res/values-en/strings.xml` (+ `plurals`, y nuevos iconos Sharp en `res/drawable/` si hacen falta).
- [ ] `AndroidManifest.xml` (solo si requiere nuevos permisos/servicios, revisando políticas Play).

### Paso 3 — Cuándo dividir en varios prompts
- **1 prompt único:** mejoras localizadas de UI/dominio sin migración ni múltiples pantallas nuevas (p. ej. calculadora de discos en entreno activo, nuevo gráfico en Progreso).
- **2–3 prompts encadenados:** features grandes que añaden nuevas tablas Room + Backup + varias pantallas nuevas:
  1. *Prompt 1 (Dominio + Datos + Migración + Backup + Tests unitarios/DAO).*
  2. *Prompt 2 (UI + ViewModel + Navegación + Strings es/en + Tests ViewModel).*
  3. *Prompt 3 (Integración con entreno activo/FGS o pulido final, si aplica).*

### Paso 4 — Plantilla maestra de prompt (lista para copiar y rellenar)

```markdown
Implementa en Ferro la siguiente feature: **[NOMBRE DE LA FEATURE]**.

Antes de empezar, lee `AGENTS.md`, `docs/SPEC.md` y `docs/design/README.md` (referido en `AGENTS.md` como `DESIGN.md`).

### 1. Objetivo y comportamiento esperado
- [Describe qué hace el usuario paso a paso, qué ve en pantalla y casos límite.]
- **Fuera de alcance en esta tarea:** [Indica explícitamente qué NO se debe tocar o dejar para un paso posterior.]

### 2. Actualización de documentación
- Actualiza `docs/SPEC.md` para reflejar [nueva ruta / ajuste / fórmula / entidad].

### 3. Capa de Dominio (`core.domain`)
- Modelos/enums en `com.davidguijo.ferro.core.domain.model`: [detallar o indicar "sin cambios"].
- Lógica pura en `com.davidguijo.ferro.core.domain`: [funciones puras, unidades canónicas `kg`/`cm`, fechas `Long` UTC con `Clock` inyectado, UUID `String`].
- Interfaces de repositorio en `com.davidguijo.ferro.core.domain.repository`: [métodos nuevos/modificados].

### 4. Capa de Datos y Backup (`core.data`)
- [Si NO hay cambios de BD: "Sin cambios en el esquema de Room."]
- [Si SÍ hay cambios de BD:]
  - Usa Room 3 (`androidx.room3`). Incrementa `FerroDatabase.SCHEMA_VERSION` de `X` a `X+1`.
  - Añade la `Migration(X, X+1)` manual en `FerroDatabaseMigrations.ALL` (prohibido `fallbackToDestructiveMigration`).
  - Exporta el esquema en `app/schemas/` y añade la prueba correspondiente en `FerroDatabaseMigrationTest`.
  - Mantén todos los DAO como `internal` dentro de `core.data`.
  - Actualiza `BackupModels.kt`, `FerroBackupJsonCodec.kt` (soportando migración desde copias de `schemaVersion` anteriores), `BackupDao.kt` y `RoomBackupRepository.kt`.

### 5. UI, Navegación y Sistema de Diseño (`core.designsystem`, `feature.*`, `navigation`)
- Arquitectura MVVM con flujo unidireccional (`@HiltViewModel`, `StateFlow<UiState>` inmutable, Composables sin lógica de negocio ni acceso a DAOs).
- Navegación: [nueva ruta `@Serializable` o integración en pantalla existente en `FerroNavHost.kt`].
- Diseño: usa únicamente tokens de `FerroTheme` (`colors`, `typography`, `spacing`, `radius`, `sizes`, `elevation`) y componentes de `core.designsystem.component`. Cero `.dp`, `.sp` o `Color` literales.
- Respeta la semántica de `brasa` (máximo una acción primaria por pantalla, texto encima siempre `onBrasa`) y la voz de Ferro (directa, sin emojis, formato localizado de números y unidades vía `Units`).
- Localización: añade todos los textos visibles en `app/src/main/res/values/strings.xml` (es) y `app/src/main/res/values-en/strings.xml` (en), con `<plurals>` donde aplique. Cero strings literales en Kotlin.

### 6. Invariantes que debes respetar
- Cero `!!` salvo justificación explícita; estilo `ktlint` (`android_studio`, max 120 cols).
- Sin nuevas dependencias externas (o justificarlas antes si son imprescindibles).
- [Añadir invariantes específicos afectados, ej. guardado inmediato en `ActiveWorkoutManager`, recálculo atómico de récords, refresco en `ON_RESUME` / medianoche, restricciones FGS `specialUse`.]

### 7. Pruebas requeridas
- `core.domain`: tests unitarios de todas las funciones nuevas y casos límite.
- `core.data`: tests de DAO (Robolectric + `TestDatabaseFactory`), repositorio y backup/migración si aplica.
- `feature.*`: tests de ViewModel con `kotlinx-coroutines-test` y `Turbine`.
- Si modificas `androidTest`, verifica también `:app:compileDebugAndroidTestKotlin`.

### 8. Verificación final
- Ejecuta `./gradlew check assembleDebug` (en Windows PowerShell `.\gradlew.bat check assembleDebug`) hasta que pase en verde sin errores de `ktlint`, Android Lint ni tests.
- Resume exactamente qué archivos creaste o modificaste, qué comandos ejecutaste y cómo probar manualmente la feature.
```

### Ejemplos rápidos de decisión para la IA
- **Ejemplo A — "Calculadora de discos para la barra en el entreno activo":**
  - *Impacto:* `core.domain` (algoritmo puro en `Units`/nuevo helper testeado para kg y lb), UI modal/sheet en `feature.workout`, `strings.xml` + `values-en/strings.xml`, sin cambios de BD ni Backup. Cabe en **1 prompt**.
- **Ejemplo B — "Notas/etiquetas o zonas de entrenamiento / plantillas de usuario":**
  - *Impacto:* nueva tabla o columna en Room 3 → requiere `SCHEMA_VERSION` + `Migration` + `app/schemas/` + `FerroDatabaseMigrationTest` + `FerroBackupJsonCodec` (migración JSON v1→v2) + `BackupDao` + UI. Conviene dividir en **2 prompts** (Datos/Dominio/Migración/Backup → UI/ViewModel).
- **Ejemplo C — "Cambiar avisos del temporizador o añadir Live/Wearable/Widget":**
  - *Impacto:* revisar sección 7 (restricciones de Android 14+ / Google Play sobre `specialUse`, `SCHEDULE_EXACT_ALARM` y `POST_NOTIFICATIONS`) y `docs/SPEC.md` ("Fuera de la v1") antes de escribir código.
