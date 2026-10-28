package com.playchess2earn.chess.sponsor

import org.mockito.ArgumentMatchers
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock

/**
 * A fund throttle that never holds a frame back (EG-626).
 *
 * The default for every test that is about what a frame *says* rather than
 * about how often one is sent; `MissionFundThrottleTest` and the throttle
 * tests in `MissionServiceTest` are the ones that close the window.
 */
fun openFundWindow(): MissionFundThrottle =
    mock(MissionFundThrottle::class.java).also {
        given(it.isWindowOpen(ArgumentMatchers.anyLong())).willReturn(true)
    }
