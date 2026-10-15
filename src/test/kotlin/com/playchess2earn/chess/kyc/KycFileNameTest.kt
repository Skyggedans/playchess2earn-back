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
    fun `bidi overrides and zero-width characters are dropped`() {
        // A right-to-left override turns "\u202Egpj.exe" into what reads as
        // "exe.jpg" on the page; the invisible ones hide inside a name.
        assertThat(sanitiseKycFileName("photo\u202Egpj.exe")).isEqualTo("photogpj.exe")
        assertThat(sanitiseKycFileName("\u202Aleft\u202B\u202C\u202Dright\u202E.png")).isEqualTo("leftright.png")
        assertThat(sanitiseKycFileName("\u2066isolate\u2067\u2068\u2069.png")).isEqualTo("isolate.png")
        assertThat(sanitiseKycFileName("\uFEFFpass\u200Bport\u200C\u200D\u200E\u200F.jpg")).isEqualTo("passport.jpg")
        assertThat(sanitiseKycFileName("\u200B\u200F\uFEFF")).isNull()
    }

    @Test
    fun `a long name is capped at 120`() {
        assertThat(sanitiseKycFileName("a".repeat(500))).hasSize(120)
    }

    @Test
    fun `the cap counts characters and never splits one in two`() {
        val smiles = "\uD83D\uDE00".repeat(200)
        val capped = sanitiseKycFileName(smiles)!!

        assertThat(capped.codePointCount(0, capped.length)).isEqualTo(120)
        assertThat(capped).isEqualTo("\uD83D\uDE00".repeat(120))
        assertThat(sanitiseKycFileName("a".repeat(119) + "\uD83D\uDE00\uD83D\uDE00")).isEqualTo("a".repeat(119) + "\uD83D\uDE00")
    }

    @Test
    fun `nothing left means none`() {
        assertThat(sanitiseKycFileName(null)).isNull()
        assertThat(sanitiseKycFileName("   ")).isNull()
        assertThat(sanitiseKycFileName("folder/")).isNull()
        assertThat(sanitiseKycFileName("\u0007\u0008")).isNull()
    }
}
