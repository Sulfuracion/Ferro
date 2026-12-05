package com.davidguijo.ferro.core.domain

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive

/**
 * Calcula los milisegundos restantes desde [nowMillis] hasta la próxima medianoche local en [zoneId].
 * Tiene en cuenta cambios de horario (DST, días de 23 h o 25 h) y garantiza al menos 1 ms.
 */
fun millisUntilNextLocalMidnight(nowMillis: Long, zoneId: ZoneId): Long {
    val nowZoned = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
    val nextMidnightMillis =
        nowZoned
            .toLocalDate()
            .plusDays(1)
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli()
    return (nextMidnightMillis - nowMillis).coerceAtLeast(1L)
}

/**
 * Emite un tick inicial `0L` y otro cada vez que el reloj inyectado cruza una medianoche local en [zoneId].
 * Si tras esperar el reloj no avanzó (p. ej. `Clock.fixed` en tests), detiene el flujo sin bucle infinito.
 */
fun localDateBoundaryTickerFlow(clock: Clock, zoneId: ZoneId): Flow<Long> = flow {
    var tick = 0L
    emit(tick)
    while (currentCoroutineContext().isActive) {
        val beforeNow = clock.millis()
        val waitMillis = millisUntilNextLocalMidnight(beforeNow, zoneId)
        delay(waitMillis)
        val afterNow = clock.millis()
        if (afterNow <= beforeNow) {
            break
        }
        tick += 1L
        emit(tick)
    }
}
