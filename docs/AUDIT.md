# Auditoría externa de Ferro

**Fecha:** 2026-12-05  
**Alcance:** revisión estática del proyecto, reglas de `AGENTS.md`, `docs/SPEC.md`, UI según `docs/design/README.md` y pruebas existentes. No se modificó código. `docs/design/DESIGN.md`, citado en `AGENTS.md`, no existe; la guía de diseño disponible es `docs/design/README.md`.

## Hallazgos

### Alto

#### [RESUELTO] A1. La última edición de una serie puede perderse si el proceso muere durante el debounce

- **Estado:** Resuelto — Se eliminó el debounce de 250 ms (`debounceMillis` / `scheduleDebouncedSave`) en `ActiveWorkoutManager` y se sustituyó por una cola de escritura inmediata y coalescente (`enqueueImmediateSave` + `drainPendingSaves`) protegida por `saveMutex`, evitando además escrituras redundantes cuando los valores parseados de una serie no cambian. Cubierto en `ActiveWorkoutManagerTest` con pruebas de persistencia inmediata sin `flushNow()`, coalescencia durante escrituras en curso con muerte simulada del proceso y finalización concurrente.
- **Archivo y línea:** `app/src/main/java/com/davidguijo/ferro/feature/workout/ActiveWorkoutManager.kt:634-657, 998-1014, 1070`.
- **Qué falla:** los cambios de peso, repeticiones, duración y distancia actualizan primero el estado en memoria y programan la escritura a Room 250 ms después. La SPEC exige guardar el entreno en cada cambio.
- **Escenario concreto:** el usuario cambia las repeticiones y, antes de que transcurran 250 ms, Android mata el proceso por presión de memoria o el usuario fuerza la detención. Al reabrir, `restoreIfNeeded()` solo puede recuperar la última versión que alcanzó Room; el último cambio desaparece. `onStop()` reduce este riesgo en una salida normal, pero no cubre una muerte abrupta.
- **Arreglo propuesto:** persistir los valores confirmados inmediatamente o usar una cola de escritura que no retrase el último valor confirmado; limitar el debounce al texto provisional de edición y vaciarlo al confirmar/perder foco. Añadir una prueba de recuperación con muerte simulada entre la edición y la escritura.

### Medio

#### [RESUELTO] M1. El servicio de notificación no se reinicia después de que Android mate el proceso

- **Estado:** Resuelto — `ActiveWorkoutService` devuelve `START_STICKY`, restaura el estado de Room/DataStore si `isRestored` es falso al recrearse y protege `startForeground` frente a `ForegroundServiceStartNotAllowedException`/`IllegalStateException`. Además, `RestTimerAlarmReceiver` llama a `ActiveWorkoutManager.onRestAlarmReceived(...)`, que conserva el temporizador vencido al restaurar para emitir el aviso y re-sincronizar la notificación persistente aprovechando la exención de alarma exacta en segundo plano. Cubierto en `ActiveWorkoutManagerTest` (con y sin descanso activo).
- **Archivo y línea:** `app/src/main/java/com/davidguijo/ferro/feature/workout/service/ActiveWorkoutService.kt:77-89`; recuperación de alarma en `app/src/main/java/com/davidguijo/ferro/feature/workout/ActiveWorkoutManager.kt:183-199`.
- **Qué falla:** el servicio devuelve `START_NOT_STICKY`. Al recuperar una alarma, `restoreIfNeeded()` vuelve a cargar el entreno y la alarma de descanso, pero no vuelve a iniciar el servicio ni a publicar la notificación de sesión.
- **Escenario concreto:** el entreno queda minimizado, el proceso es reclamado y el siguiente descanso despierta el receptor. La alerta de ese descanso puede emitirse, pero el cronómetro/notificación persistente no reaparece mientras la app siga en segundo plano. Solo se resincroniza cuando `MainActivity.onStart()` vuelve a ejecutarse.
- **Arreglo propuesto:** definir una recuperación del servicio compatible con las restricciones de inicio en segundo plano de Android: restaurar estado antes de publicar la notificación, y volver a iniciar/sincronizar el servicio desde los puntos de entrada permitidos. Probar muerte del proceso y reapertura tanto con descanso activo como sin descanso.

#### [RESUELTO] M2. Finalizar entreno y guardar récords no es una operación atómica

- **Estado:** Resuelto — Se añadió `WorkoutDao.saveCompletedWorkoutWithRecords(...)` anotado con `@Transaction` y `PersonalRecordRepository.saveCompletedWorkoutAndRecords(...)`, que detecta los récords batidos y persiste en una única transacción de Room tanto la sesión `COMPLETED` (con ejercicios y series) como sus `personal_records`. `ActiveWorkoutManager.finishWorkout` usa ahora esta operación atómica; cubierto con prueba de rollback transaccional en `ActiveWorkoutManagerTest`.
- **Archivo y línea:** `app/src/main/java/com/davidguijo/ferro/feature/workout/ActiveWorkoutManager.kt:875-902`.
- **Qué falla:** primero se guarda el entreno completado y luego, en otra llamada, se calculan y persisten los récords. Si el proceso cae entre ambas operaciones, queda una sesión completada sin sus récords; no se observa un recálculo automático de récords al arrancar.
- **Escenario concreto:** el usuario termina una sesión con un nuevo máximo; Room confirma la sesión y Android mata el proceso antes de `evaluateAndSaveRecordsForCompletedWorkout`. El historial conserva la sesión, pero el resumen o progreso no registra el récord hasta que haya otra operación que lo recalcule.
- **Arreglo propuesto:** guardar sesión y récords dentro de una transacción de aplicación/Room, o hacer idempotente y automático el recálculo de récords pendientes al restaurar.

#### [DECISIÓN DE PRODUCTO — SIN CAMBIOS] M3. La estimación Epley de 1RM descarta series de más de 12 repeticiones sin que la SPEC lo limite

- **Estado:** Sin cambios por decisión de producto — Se mantiene de momento el rango 1–12 repeticiones para Epley tal como está implementado y cubierto de forma consistente en `Records.kt`, `WorkoutDao.kt` y `RecordsTest.kt`.
- **Archivo y línea:** `app/src/main/java/com/davidguijo/ferro/core/domain/Records.kt:33-42, 80-92`; la consulta de gráfica también limita el rango en `app/src/main/java/com/davidguijo/ferro/core/data/local/dao/WorkoutDao.kt:186-190`.
- **Qué falla:** el producto especifica 1RM estimado mediante Epley, pero el cálculo solo acepta de 1 a 12 repeticiones. La aplicación omite silenciosamente la estimación en una serie válida de 13 o más repeticiones.
- **Escenario concreto:** completar 85 kg × 15 genera un cálculo Epley de 127,5 kg, pero no actualiza el récord 1RM ni la serie de progreso. La prueba actual codifica el límite como comportamiento esperado, no como una decisión recogida en la SPEC.
- **Arreglo propuesto:** acordar y documentar un rango de repeticiones de producto, y aplicar el mismo rango al cálculo de récords, gráficas, tablas y pruebas. Si se mantiene el límite, mostrar que esa serie no se usa para estimar.

#### [RESUELTO] M4. Las estadísticas basadas en la fecha pueden quedar obsoletas hasta que emita otro Flow

- **Estado:** Resuelto — Se añadió `millisUntilNextLocalMidnight` / `localDateBoundaryTickerFlow` en `DateBoundaryCalculations.kt` (usando `Clock` y `ZoneId`, compatible con DST) y `refreshForCurrentDate()` conectado a `Lifecycle.Event.ON_RESUME` en `ProgressScreen`/`ProgressViewModel` y `TrainScreen`/`TrainViewModel`. Cubierto con pruebas en `DateBoundaryCalculationsTest`, `ProgressStatsDaoAndViewModelTest` y `TrainViewModelTest`.
- **Archivo y línea:** `app/src/main/java/com/davidguijo/ferro/feature/progress/ProgressViewModel.kt:80-109, 145-150`; racha en `app/src/main/java/com/davidguijo/ferro/feature/workout/TrainViewModel.kt:91-103, 116-137`.
- **Qué falla:** la semana actual, el volumen semanal, la racha y la recuperación se calculan al recibir emisiones de repositorios. No hay un evento temporal que fuerce el recálculo al cruzar medianoche o el inicio de semana mientras la pantalla sigue abierta.
- **Escenario concreto:** la app permanece abierta al cambiar de semana. La racha de Entrenar y el resumen “esta semana” pueden seguir mostrando la semana anterior hasta que cambien ajustes/datos o se recree la pantalla.
- **Arreglo propuesto:** refrescar cálculos al reanudar la pantalla y programar un tick en el próximo límite local relevante (medianoche/inicio de semana), usando el `Clock` inyectado para poder probarlo. Los cálculos actuales sí usan `java.time` y `ZoneId`, por lo que las fronteras de calendario y el cambio horario no presentan un defecto aritmético evidente.

#### [RESUELTO] M5. La copia JSON no contiene las fotos, pese a que la SPEC la llama completa

- **Estado:** Resuelto — Se actualizó `docs/SPEC.md` para explicitar que la copia JSON exporta todos los datos estructurados y excluye los archivos multimedia de `filesDir/photos`. En `RoomBackupRepository`, `exportJson()` omite `progressPhotos` al codificar el JSON y `sanitizeForeignKeys()` filtra cualquier entrada de foto entrante cuyo archivo local no exista en `photosDir` (o contenga rutas inseguras), evitando referencias huérfanas. Cubierto en `BackupRepositoryAndViewModelTest`.
- **Archivo y línea:** `app/src/main/java/com/davidguijo/ferro/core/data/repository/RoomBackupRepository.kt:54-78, 96-155`; DTO de fotos en `app/src/main/java/com/davidguijo/ferro/core/data/backup/FerroBackupJsonCodec.kt:219-228`; aviso visible en `app/src/main/res/values/strings.xml:499`.
- **Qué falla:** el JSON conserva filas y nombres de archivo de foto, pero no el contenido de `filesDir/photos`. La pantalla informa “Las fotos de progreso no se incluyen en esta versión”, así que la limitación está declarada; aun así, exportar/importar el JSON no restituye las fotos y no cumple literalmente “JSON completo”.
- **Escenario concreto:** se importa el backup en otro teléfono: aparecen las entradas de foto en la galería, pero sus archivos no existen en el almacenamiento privado y no se pueden mostrar.
- **Arreglo propuesto:** incluir bytes de foto en el formato de backup y restaurarlos con nombres seguros, o cambiar la SPEC para definir explícitamente que “completo” excluye medios y evitar importar referencias huérfanas.

#### [RESUELTO] M6. Falta cobertura de integración en los puntos de mayor riesgo

- **Estado:** Resuelto — Se añadió la suite de integración Robolectric `WorkoutServiceAndAlarmIntegrationTest` (cubre `RestTimerAlarmScheduler` con permiso exacto concedido/denegado, `RestTimerAlertNotifier` con/sin `POST_NOTIFICATIONS` y sonido, `WorkoutNotificationFactory`, y ciclo de vida/acciones de `ActiveWorkoutService` con `START_STICKY` tras recreación) ejecutada en `./gradlew check`, además de las pruebas instrumentadas en `WorkoutNotificationAndAlarmInstrumentedTest` verificadas en compilación con `:app:compileDebugAndroidTestKotlin`.
- **Archivos relacionados:** `app/src/test/java/com/davidguijo/ferro/feature/workout/ActiveWorkoutManagerTest.kt`; `app/src/androidTest/java/com/davidguijo/ferro/core/data/local/FerroDatabaseMigrationTest.kt`; implementación del scheduler/receptor en `app/src/main/java/com/davidguijo/ferro/feature/workout/service/RestTimerAlarmScheduler.kt:21-45` y `RestTimerAlarmReceiver.kt:20-39`.
- **Qué falta:** hay pruebas de cálculo, manager, DAOs y migración, pero no una prueba que atraviese escritura pendiente → muerte/restauración del proceso, ni pruebas instrumentadas del FGS/receptor con alarma exacta denegada, notificaciones denegadas, Doze o ahorro de batería. La base está en esquema v1 y no necesita migración todavía; el test actual no puede demostrar futuras migraciones por sí solo.
- **Escenario concreto:** una regresión en `PendingIntent`, permisos o la secuencia de restauración pasa los tests unitarios y solo se descubre en un dispositivo real tras bloquear pantalla o matar el proceso.
- **Arreglo propuesto:** añadir pruebas instrumentadas de restauración y notificación/alarma en los niveles de API admitidos y una prueba de escritura pendiente. Mantener el test de migración como requisito al incrementar `SCHEMA_VERSION`.

### Bajo

#### [RESUELTO] B1. Hay texto visible escrito directamente en la pantalla de edición del historial

- **Estado:** Resuelto — Se sustituyeron los textos literales `"Reps"`, `"s"`, `"m"`, `"RPE"` en `SessionDetailScreen` y `"—"` en `RoutineUiFormatting` por recursos localizados en `values/strings.xml` y `values-en/strings.xml` (`active_set_col_reps`, `active_set_col_rpe`, `session_edit_unit_seconds`, `session_edit_unit_meters`, `routine_set_summary_empty`).
- **Archivo y línea:** `app/src/main/java/com/davidguijo/ferro/feature/history/SessionDetailScreen.kt:906, 918, 930, 942, 951, 963`; también `app/src/main/java/com/davidguijo/ferro/feature/routines/RoutineUiFormatting.kt:122`.
- **Qué falla:** los labels `Reps`, `s`, `m`, `RPE` y el guion usado como estado vacío se escriben directamente en Kotlin y no desde recursos. Aunque varias sean abreviaturas comunes, esto incumple la regla de recursos localizados y dificulta futuros ajustes de accesibilidad/idioma.
- **Escenario concreto:** una corrección terminológica o de accesibilidad debe cambiarse en código y no puede variar por configuración regional.
- **Arreglo propuesto:** mover los labels a `strings.xml` y `values-en/strings.xml` (con plurals solo donde el texto dependa del número).

#### [RESUELTO] B2. Algunas pantallas usan tamaños literales en vez de tokens Ferro

- **Estado:** Resuelto — Se ampliaron `FerroSizes`, `FerroSpacing` (`spaceHalf`) y `FerroRadius` (`xs`) en `core.designsystem.theme` y se sustituyeron los `.dp` literales en `CalendarScreen`, `ActiveWorkoutMiniBar`, `ActiveSetRow` y `BodyMeasurementFormSheet`. En `RoutineUiFormatting`, `supersetAccentColor` alterna ahora tokens neutros (`inkMuted` / `inkSubtle`) sin reciclar `setWarmup`, `setDrop`, `brasaText` ni `success`.
- **Archivo y línea:** colores de superseries en `app/src/main/java/com/davidguijo/ferro/feature/routines/RoutineUiFormatting.kt:24-33`; dimensiones en `feature/history/CalendarScreen.kt:308, 322, 326, 329`, `feature/workout/ActiveWorkoutMiniBar.kt:72`, `feature/workout/ActiveSetRow.kt:745-750` y `feature/body/BodyMeasurementFormSheet.kt:285, 292`.
- **Qué falla:** hay dimensiones `.dp` directas en pantallas/componentes de feature. Además, el color por grupo de superserie recicla `setWarmup`, `setDrop`, `brasaText` y `success`; la guía reserva la brasa para acción principal, serie completada y récords, y esos colores semánticos pierden su significado al marcar grupos.
- **Escenario concreto:** al ajustar el sistema de diseño, esos elementos no siguen los tokens y quedan con medidas distintas al resto de la interfaz.
- **Arreglo propuesto:** completar tokens/componentes de `core.designsystem` para los tamaños necesarios y consumirlos desde las pantallas; asignar a superseries un tratamiento neutral permitido por la guía, sin reutilizar colores reservados.

## Revisión transversal solicitada

- **Pérdida de datos:** el guardado atómico de un agregado de entreno y el borrado/reemplazo por tablas del backup sí están anotados con `@Transaction` (`WorkoutDao.kt:419-445`, `BackupDao.kt:120-188`). El riesgo principal encontrado es la ventana de 250 ms y la separación sesión/récords.
- **Unidades y volumen:** `Units.kt` conserva kg/cm como unidades canónicas y usa factores internacionales; la consulta de volumen semanal incluye peso corporal lastrado/asistido según el último peso corporal registrado (`WorkoutDao.kt:267-315`). No encontré un error demostrable en kg/lb o en los cálculos de racha con los casos revisados.
- **Temporizador y Android:** el scheduler comprueba `canScheduleExactAlarms()`, cae a `setAndAllowWhileIdle` y captura `SecurityException` (`RestTimerAlarmScheduler.kt:21-45`). Sin permiso exacto la alarma puede retrasarse en Doze, limitación ya reflejada en la SPEC. Con `POST_NOTIFICATIONS` denegado Android no muestra la notificación FGS en el panel, aunque el servicio pueda arrancar; el código también suprime la alerta de descanso en ese caso. La vibración se intenta por separado. Referencias: [alarmas en Android](https://developer.android.com/develop/background-work/services/alarms), [tipo specialUse para FGS](https://developer.android.com/develop/background-work/services/fgs/service-types) y [permiso de notificaciones](https://developer.android.com/develop/ui/compose/notifications/notification-permission).
- **Reglas de capas:** no encontré `!!` en el código principal ni imports de DAO fuera de `core.data`. Las pantallas usan mayoritariamente `FerroTheme`; B1 y B2 son las excepciones localizadas.
- **Rendimiento:** no vi una señal de bloqueo de hilo principal ni scopes globales filtrados en los flujos inspeccionados. Unos 300 entrenos completados son una carga pequeña para las consultas agregadas actuales; no encontré una razón concreta para priorizar optimización antes de corregir A1/M1.

## Resumen

| Gravedad | Cantidad | Estado final |
| --- | ---: | --- |
| Crítico | 0 | — |
| Alto | 1 | A1 resuelto |
| Medio | 6 | M1, M2, M4, M5, M6 resueltos; M3 sin cambios por decisión de producto |
| Bajo | 2 | B1, B2 resueltos |

## Recomendación antes del uso diario

1. ~~Corregir A1 y verificar con una prueba de muerte/restauración del proceso mientras hay una edición pendiente.~~ *(Resuelto)*
2. ~~Corregir M1 para que el estado minimizado recupere la notificación/servicio tras una muerte del proceso dentro de las restricciones Android.~~ *(Resuelto)*
3. ~~Hacer atómica o recuperable la generación de récords (M2)~~ *(Resuelto)* y ~~fijar explícitamente la política 1RM de más de 12 repeticiones (M3)~~ *(Sin cambios por decisión de producto)*.
4. ~~Acordar si las fotos forman parte del backup completo (M5)~~ *(Resuelto: excluidas de JSON en SPEC y saneadas al importar)* y ~~añadir pruebas de alarma/notificación en dispositivo (M6)~~ *(Resuelto)*.

La tarea `./gradlew check assembleDebug` terminó correctamente (`BUILD SUCCESSFUL`). Gradle informó que los tests unitarios estaban `UP-TO-DATE`; por tanto, la ejecución no volvió a ejecutar las clases de test ya cacheadas. No se ejecutó una prueba instrumentada en dispositivo.
