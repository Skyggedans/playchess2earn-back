package com.playchess2earn.chess.shared.config

import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonTypeName
import com.fasterxml.jackson.databind.DatabindContext
import com.fasterxml.jackson.databind.JavaType
import com.fasterxml.jackson.databind.jsontype.PolymorphicTypeValidator
import com.fasterxml.jackson.databind.jsontype.impl.ClassNameIdResolver
import com.fasterxml.jackson.databind.type.TypeFactory


/**
 * Writes the `@JsonTypeName` value when available, otherwise falls back to
 * the fully-qualified class name. Lets us rename or move annotated DTOs
 * without invalidating cached payloads, while keeping stdlib types
 * (ArrayList, LinkedHashMap, …) working through plain FQN resolution.
 */
class HybridTypeIdResolver(
    baseType: JavaType,
    typeFactory: TypeFactory,
    validator: PolymorphicTypeValidator,
    private val byLogicalName: Map<String, Class<*>>,
) : ClassNameIdResolver(baseType, typeFactory, validator) {

    override fun idFromValueAndType(value: Any?, suggestedType: Class<*>): String =
        suggestedType.getAnnotation(JsonTypeName::class.java)?.value
            ?: super.idFromValueAndType(value, suggestedType)

    override fun idFromValue(value: Any): String =
        idFromValueAndType(value, value::class.java)

    override fun typeFromId(context: DatabindContext, id: String): JavaType {
        if ('.' !in id) {
            byLogicalName[id]?.let { return context.typeFactory.constructType(it) }
        }

        return super.typeFromId(context, id)
    }

    override fun getMechanism(): JsonTypeInfo.Id = JsonTypeInfo.Id.CUSTOM
}
