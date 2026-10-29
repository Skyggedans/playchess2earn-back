package com.playchess2earn.chess.lobby

/**
 * One kind of capture a Full seat can be held to keep live (GR-PRES-17).
 *
 * Named after LiveKit's track sources, which are what the capture monitor
 * compares a seat with: a source counts as live only while its track is
 * published and unmuted.
 */
enum class CaptureSource {
    CAMERA,
    MICROPHONE,
    SCREEN_SHARE,
}
