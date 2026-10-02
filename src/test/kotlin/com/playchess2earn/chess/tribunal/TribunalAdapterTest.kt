package com.playchess2earn.chess.tribunal

import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify


class TribunalAdapterTest {

    private val tribunalService = mock(TribunalService::class.java)
    private val adapter = TribunalAdapter(tribunalService)

    @Test
    fun delegatesToTheTribunalService() {
        adapter.openCaseFromComplaint(3L, "g1", 2, "accused", "reporter", "was abusive in chat")

        verify(tribunalService).openCaseFromComplaint(3L, "g1", 2, "accused", "reporter", "was abusive in chat")
    }
}
