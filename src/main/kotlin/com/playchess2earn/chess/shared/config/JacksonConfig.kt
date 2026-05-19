package com.playchess2earn.chess.shared.config

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonTypeName
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.jsontype.BasicPolymorphicTypeValidator
import com.fasterxml.jackson.databind.jsontype.impl.StdTypeResolverBuilder
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import org.springframework.core.type.filter.AnnotationTypeFilter


@Configuration
class JacksonMapper {
    @Bean
    @Primary
    fun mapper(): ObjectMapper = jacksonObjectMapper()
        .setSerializationInclusion(JsonInclude.Include.NON_NULL)

    @Bean("redisMapper")
    fun redisMapper(): ObjectMapper {
        val mapper = jacksonObjectMapper()
            .setSerializationInclusion(JsonInclude.Include.NON_NULL)

        // Discover @JsonTypeName-annotated classes under our base package.
        // ClassPathScanningCandidateComponentProvider only walks top-level
        // classes, so we add nested ones (LichessCacheEntry) by hand below.
        val scanner = ClassPathScanningCandidateComponentProvider(false).apply {
            addIncludeFilter(AnnotationTypeFilter(JsonTypeName::class.java))
        }
        val annotatedClasses = scanner
            .findCandidateComponents("com.playchess2earn.chess")
            .map { Class.forName(it.beanClassName) } +
            listOf(com.playchess2earn.chess.game.GameService.LichessCacheEntry::class.java)

        val byLogicalName = annotatedClasses.associateBy {
            it.getAnnotation(JsonTypeName::class.java).value
        }

        val validator = BasicPolymorphicTypeValidator
            .builder()
            .allowIfSubType(Any::class.java)
            .build()

        val resolver = HybridTypeIdResolver(
            baseType = mapper.typeFactory.constructType(Any::class.java),
            typeFactory = mapper.typeFactory,
            validator = validator,
            byLogicalName = byLogicalName,
        )

        // Plain StdTypeResolverBuilder so useForType always returns true:
        // Spring Data Redis serialises cache values via `writeValueAsBytes(t)`
        // which sees the runtime class, not the cache's declared Object base.
        // Without a permissive builder, standalone final DTOs (the bulk of
        // our caches) would be written without a `@type` tag and become
        // un-readable. The hybrid resolver still keeps the wire compact
        // (logical names for our own types, FQN only for stdlib types).
        val typer = StdTypeResolverBuilder()
            .init(JsonTypeInfo.Id.CUSTOM, resolver)
            .inclusion(JsonTypeInfo.As.PROPERTY)
            .typeProperty("@type")

        mapper.setDefaultTyping(typer)

        return mapper
    }
}
