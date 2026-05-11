package com.playchess2earn.chess

import com.playchess2earn.chess.props.CorsProperties
import com.playchess2earn.chess.props.JwtProperties
import com.playchess2earn.chess.props.LiveKitProperties
import com.playchess2earn.chess.props.MailProperties
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity

@EnableMethodSecurity
@SpringBootApplication
@EnableScheduling
@EnableAsync
@EnableConfigurationProperties(
    CorsProperties::class,
    JwtProperties::class,
    LiveKitProperties::class,
    MailProperties::class
)
//@EnableSpringDataWebSupport(pageSerializationMode = EnableSpringDataWebSupport.PageSerializationMode.VIA_DTO)
class ChessApplication

fun main(args: Array<String>) {
    runApplication<ChessApplication>(*args)
}
