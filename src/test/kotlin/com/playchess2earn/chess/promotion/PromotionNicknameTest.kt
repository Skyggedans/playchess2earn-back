package com.playchess2earn.chess.promotion

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PromotionNicknameTest {
    @Test
    fun `a nickname keeps its first two characters and its last one`() {
        assertThat(PromotionNickname.mask("Morozov")).isEqualTo("Mo***v")
        assertThat(PromotionNickname.mask("Moon")).isEqualTo("Mo***n")
    }

    @Test
    fun `a short nickname gives less of itself away and never the whole of it`() {
        assertThat(PromotionNickname.mask("Max")).isEqualTo("M***x")
        assertThat(PromotionNickname.mask("Mo")).isEqualTo("M***")
        assertThat(PromotionNickname.mask("M")).isEqualTo("M***")
        assertThat(PromotionNickname.mask("")).isEqualTo("***")
    }
}
