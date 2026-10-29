package com.playchess2earn.chess.lobby

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Each Full seat's declaration, and what the seat is held to because of it
 * (GR-PRES-17, EG-639).
 *
 * The client says with its create, accept or search whether its device can
 * share a whole screen (`screenCapable`), and the seat is stored as a
 * [SeatCaptureConsent]: camera and microphone, plus the screen when it can. A
 * seat that sent nothing is undeclared — a client from before the field, or a
 * challenge accepted from the notification bell — and stores nothing; what it
 * is held to is [RecordingProperties.enforceUndeclared].
 */
@Service
class SeatCaptureService(
    private val repository: SeatCaptureConsentRepository,
    private val properties: RecordingProperties,
) {
    /**
     * Stores [userId]'s declaration for [lobby] — only for a recordable board,
     * only when [screenCapable] was sent.
     *
     * Runs in the transaction that seats the player, so the record commits with
     * the seat or not at all. An Off board stores nothing: nothing is recorded
     * there, so nothing was consented to.
     */
    fun declare(
        lobby: LobbyGame,
        userId: Long,
        screenCapable: Boolean?,
    ) {
        if (!lobby.recordable) return
        if (screenCapable == null) return

        repository.save(
            SeatCaptureConsent(
                lobbyId = lobby.id,
                userId = userId,
                requiresCamera = true,
                requiresMicrophone = true,
                requiresScreen = screenCapable,
                declaredAt = Instant.now(),
            ),
        )
    }

    /**
     * What [userId]'s seat at [lobbyId] must keep live (GR-PRES-17); empty when
     * nothing is enforced.
     *
     * Asked only of a Full board: an Off board has no row, and the undeclared
     * answer below would hold it to sources nobody agreed to.
     */
    @Transactional(readOnly = true)
    fun requiredSources(
        lobbyId: String,
        userId: Long,
    ): Set<CaptureSource> =
        repository.findByLobbyIdAndUserId(lobbyId, userId)?.requiredSources
            ?: undeclaredSources()

    /**
     * Nothing while the client that declares is not yet deployed, so nobody is
     * forfeited for a source their client cannot publish. Once undeclared seats
     * are enforced, camera and microphone, so that leaving the field out is no
     * way around the rule.
     */
    private fun undeclaredSources(): Set<CaptureSource> =
        if (properties.enforceUndeclared) {
            setOf(CaptureSource.CAMERA, CaptureSource.MICROPHONE)
        } else {
            emptySet()
        }
}
