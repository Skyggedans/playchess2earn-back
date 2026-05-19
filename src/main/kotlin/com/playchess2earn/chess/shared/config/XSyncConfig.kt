package com.playchess2earn.chess.shared.config

import com.antkorwin.xsync.XSync
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration


@Configuration
class XSyncConfig {
    @Bean
    fun intXSync() = XSync<Int>()

    @Bean
    fun longXSync() = XSync<Long>()

    @Bean
    fun xSync() = XSync<String>()
}