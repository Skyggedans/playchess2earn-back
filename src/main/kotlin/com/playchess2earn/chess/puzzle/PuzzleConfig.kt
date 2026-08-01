package com.playchess2earn.chess.puzzle

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration
class PuzzleConfig {
    /**
     * The day-streak rule is "a calendar day", so it has to be testable without
     * waiting for midnight. Conditional so that if the application ever grows a
     * clock of its own, this one steps aside rather than competing with it.
     */
    @Bean
    @ConditionalOnMissingBean(Clock::class)
    fun puzzleClock(): Clock = Clock.systemUTC()
}
