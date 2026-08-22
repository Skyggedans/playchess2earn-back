package com.playchess2earn.chess.sponsor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.random.Random

class SponsorSlugGeneratorTest {
    private val fixed = Random(42)

    @Test
    fun `a company name becomes the address people will read`() {
        assertThat(SponsorSlugGenerator.derive("Nordwing Aviation AB")).isEqualTo("nordwing-aviation-ab")
    }

    @Test
    fun `punctuation collapses rather than doubling up`() {
        assertThat(SponsorSlugGenerator.derive("Nordwing  --  Aviation!")).isEqualTo("nordwing-aviation")
    }

    @Test
    fun `two spellings of the same brand collide, which is the point`() {
        // Collisions are ordinary, not exceptional. The service resolves them
        // with a suffix and the UNIQUE index arbitrates a race.
        assertThat(SponsorSlugGenerator.derive("Nordwing Aviation"))
            .isEqualTo(SponsorSlugGenerator.derive("nordwing, aviation"))
    }

    @Test
    fun `a name with no latin letters still gets an address`() {
        val slug = SponsorSlugGenerator.derive("Аэрофлот", fixed)

        assertThat(slug).hasSize(4)
        assertThat(slug).matches("[a-z0-9]+")
    }

    @Test
    fun `a name too short to be an address is padded rather than refused`() {
        assertThat(SponsorSlugGenerator.derive("AB", fixed)).matches("[a-z0-9]{4}")
    }

    @Test
    fun `a suffix keeps the readable stem so the address still looks like its owner`() {
        val suffixed = SponsorSlugGenerator.withSuffix("nordwing-aviation", fixed)

        assertThat(suffixed).startsWith("nordwing-aviation-")
        assertThat(suffixed).matches("nordwing-aviation-[a-z0-9]{4}")
    }

    @Test
    fun `a very long name is cut before it is suffixed, never after`() {
        val long = SponsorSlugGenerator.derive("A".repeat(20) + " " + "B".repeat(60))

        assertThat(long.length).isLessThanOrEqualTo(48)
        assertThat(SponsorSlugGenerator.withSuffix(long, fixed).length).isLessThanOrEqualTo(48)
    }

    @Test
    fun `a slug never begins or ends with a separator`() {
        assertThat(SponsorSlugGenerator.derive("  ...Nordwing...  ")).isEqualTo("nordwing")
    }
}
