package com.davidguijo.ferro.core.domain

import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DateBoundaryCalculationsTest {
    @Test
    fun `millisUntilNextLocalMidnight calcula exactamente el tiempo restante en dia normal`() {
        val utc = ZoneOffset.UTC
        val oneSecondBeforeMidnight =
            LocalDateTime.of(2026, 11, 22, 23, 59, 59).toInstant(utc).toEpochMilli()
        assertEquals(1_000L, millisUntilNextLocalMidnight(oneSecondBeforeMidnight, utc))

        val oneMsBeforeMidnight =
            LocalDateTime.of(2026, 11, 22, 23, 59, 59, 999_000_000).toInstant(utc).toEpochMilli()
        assertEquals(1L, millisUntilNextLocalMidnight(oneMsBeforeMidnight, utc))

        val exactMidnight =
            LocalDateTime.of(2026, 11, 23, 0, 0, 0).toInstant(utc).toEpochMilli()
        assertEquals(86_400_000L, millisUntilNextLocalMidnight(exactMidnight, utc))
    }

    @Test
    fun `millisUntilNextLocalMidnight respeta dias de 23h y 25h por cambio de horario DST`() {
        val madrid = ZoneId.of("Europe/Madrid")

        // En 2026 el cambio de primavera en Europa es el 29 de marzo (día de 23 horas)
        val springStart =
            LocalDateTime.of(2026, 3, 29, 0, 0, 0).atZone(madrid).toInstant().toEpochMilli()
        assertEquals(23L * 3_600_000L, millisUntilNextLocalMidnight(springStart, madrid))

        // En 2026 el cambio de otoño en Europa es el 25 de octubre (día de 25 horas)
        val autumnStart =
            LocalDateTime.of(2026, 10, 25, 0, 0, 0).atZone(madrid).toInstant().toEpochMilli()
        assertEquals(25L * 3_600_000L, millisUntilNextLocalMidnight(autumnStart, madrid))
    }

    @Test
    fun `localDateBoundaryTickerFlow emite al cruzar medianoche y se detiene si el reloj no avanza`() = runTest {
        val utc = ZoneOffset.UTC
        val beforeMidnight = LocalDateTime.of(2026, 11, 22, 23, 59, 59).toInstant(utc).toEpochMilli()
        val afterMidnight = LocalDateTime.of(2026, 11, 23, 0, 0, 1).toInstant(utc).toEpochMilli()
        var currentMillis = beforeMidnight
        val mutableClock =
            object : Clock() {
                override fun getZone(): ZoneId = utc

                override fun withZone(zone: ZoneId): Clock = this

                override fun instant(): Instant = Instant.ofEpochMilli(currentMillis)

                override fun millis(): Long = currentMillis
            }

        val ticks = mutableListOf<Long>()
        val job =
            launch {
                localDateBoundaryTickerFlow(mutableClock, utc).take(2).toList(ticks)
            }
        testScheduler.runCurrent()
        assertEquals(listOf(0L), ticks)

        currentMillis = afterMidnight
        testScheduler.advanceTimeBy(1_000L)
        testScheduler.runCurrent()
        assertEquals(listOf(0L, 1L), ticks)
        job.cancel()
    }
}
