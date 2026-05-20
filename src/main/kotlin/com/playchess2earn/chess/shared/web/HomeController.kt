package com.playchess2earn.chess.shared.web

import org.springframework.boot.info.BuildProperties
import org.springframework.core.env.Environment
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.lang.management.ManagementFactory
import java.time.Duration
import java.time.Instant


@RestController
@RequestMapping("/")
class HomeController(
    // Null in dev runs that skip `gradle bootBuildInfo` (e.g. IDE main).
    private val buildProperties: BuildProperties?,
    private val environment: Environment,
) {
    private val startedAt: Instant =
        Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().startTime)

    @GetMapping
    fun home(): Map<String, Any?> = mapOf(
        "app" to "Playchess2Earn Server",
        "version" to (buildProperties?.version ?: "dev"),
        "buildTime" to buildProperties?.time?.toString(),
        "startedAt" to startedAt.toString(),
        "uptime" to formatUptime(Duration.between(startedAt, Instant.now())),
        "profiles" to environment.activeProfiles.toList(),
    )

    private fun formatUptime(d: Duration): String {
        val days = d.toDays()
        val hours = d.toHoursPart()
        val minutes = d.toMinutesPart()
        val seconds = d.toSecondsPart()

        return buildString {
            if (days > 0) append("${days}d ")
            if (hours > 0 || days > 0) append("${hours}h ")
            if (minutes > 0 || hours > 0 || days > 0) append("${minutes}m ")
            append("${seconds}s")
        }
    }
}
