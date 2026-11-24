package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.fairplay.FairPlayConsentService
import org.mockito.Answers
import org.mockito.Mockito.mock

/**
 * A consent service under which every player has given the current
 * proctoring consent (EG-825) — for the tests about something else that
 * start a paid session on the way.
 */
fun consentingPlayers(): FairPlayConsentService =
    mock(FairPlayConsentService::class.java) { invocation ->
        if (invocation.method.returnType == java.lang.Boolean.TYPE) true else Answers.RETURNS_DEFAULTS.answer(invocation)
    }
