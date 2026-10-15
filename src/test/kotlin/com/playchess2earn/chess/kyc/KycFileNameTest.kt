package com.playchess2earn.chess.kyc

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class KycFileNameTest {
    @Test
    fun `only the last path segment survives`() {
        assertThat(sanitiseKycFileName("a/b/c.jpg")).isEqualTo("c.jpg")
        assertThat(sanitiseKycFileName("C:\\Users\\john\\me.png")).isEqualTo("me.png")
        assertThat(sanitiseKycFileName("..\\..\\x.jpg")).isEqualTo("x.jpg")
    }

    @Test
    fun `control characters are dropped and the name is trimmed`() {
        assertThat(sanitiseKycFileName("  pass\u0000port\n.jpg \t")).isEqualTo("passport.jpg")
    }

    @Test
    fun `a long name is capped at 120`() {
        assertThat(sanitiseKycFileName("a".repeat(500))).hasSize(120)
    }

    @Test
    fun `nothing left means none`() {
        assertThat(sanitiseKycFileName(null)).isNull()
        assertThat(sanitiseKycFileName("   ")).isNull()
        assertThat(sanitiseKycFileName("folder/")).isNull()
        assertThat(sanitiseKycFileName("\u0007\u0008")).isNull()
    }
}
