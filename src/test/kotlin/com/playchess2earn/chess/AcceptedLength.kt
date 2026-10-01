package com.playchess2earn.chess

import jakarta.validation.constraints.Size
import kotlin.reflect.KClass

/**
 * How long a value a request DTO lets through on [field]: the `max` of its
 * `@field:Size`. Read off the DTO rather than written down again, so a test
 * that stores this much fails the day a form starts accepting more than its
 * column holds (EG-500).
 */
fun acceptedLength(
    dto: KClass<*>,
    field: String,
): Int =
    requireNotNull(dto.java.getDeclaredField(field).getAnnotation(Size::class.java)) {
        "${dto.simpleName}.$field carries no @field:Size"
    }.max
