package com.playchess2earn.chess.sponsor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The arena's sponsor card shows the brand's own words as they stand today —
 * and nothing when the brand wrote none.
 */
class SponsorBlurbAdapterTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var adapter: SponsorBlurbAdapter
    private lateinit var brand: Sponsor

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        adapter = SponsorBlurbAdapter(sponsors)
        brand = sponsors.save(
            Sponsor(slug = "nordwing", name = "NORDWING", accent = "#c9d645", status = SponsorStatus.VERIFIED),
        )
    }

    @Test
    fun aBrandsWordsAreReadAsTheyStandToday() {
        sponsors.save(
            Sponsor(
                id = brand.id,
                slug = "nordwing",
                name = "NORDWING",
                about = "Nordic routes, chess on board.",
                accent = "#c9d645",
                status = SponsorStatus.VERIFIED,
            ),
        )

        assertThat(adapter.aboutOf(brand.id!!)).isEqualTo("Nordic routes, chess on board.")
    }

    @Test
    fun aBrandThatWroteNothingHasNoWordsToShow() {
        // The fixture brand never wrote an about; a blank one counts as none too.
        assertThat(adapter.aboutOf(brand.id!!)).isNull()

        sponsors.save(
            Sponsor(id = brand.id, slug = "nordwing", name = "NORDWING", about = "   ", status = SponsorStatus.VERIFIED),
        )

        assertThat(adapter.aboutOf(brand.id!!)).isNull()
        assertThat(adapter.aboutOf(999L)).isNull()
    }
}
