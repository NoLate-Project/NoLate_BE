package com.noLate.schedule.domain

import com.noLate.subscription.domain.SubscriptionPlan
import java.time.Instant

/** A reminder and a paid traffic lookup may be due at different times. */
internal object DepartureRefreshPlan {
    private val car = listOf(60, 30, 10)
    private const val TRANSIT = 15

    fun first(mode: ScheduleTravelMode?, plan: SubscriptionPlan?, departure: Instant, now: Instant): Int =
        when {
            mode == ScheduleTravelMode.TRANSIT && departure.minusSeconds(TRANSIT * 60L) > now -> TRANSIT
            mode == ScheduleTravelMode.CAR && plan == SubscriptionPlan.PREMIUM ->
                car.firstOrNull { departure.minusSeconds(it * 60L) > now } ?: 0
            else -> 0
        }

    // Never replay missed windows, even when the previous estimate has moved departure forward.
    fun remaining(minutes: Int, departure: Instant, now: Instant): Int =
        if (minutes in car) car.firstOrNull { it <= minutes && departure.minusSeconds(it * 60L) > now } ?: 0
        else 0

    fun isCar(minutes: Int) = minutes in car
}
