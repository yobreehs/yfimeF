package io.github.chsbuffer.revancedxposed.spotify.misc

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnnoyingWindowsTest {

    @Test
    fun blocksOfferRoutes() {
        assertTrue(isPremiumOfferUri("spotify:internal:pm-bottomsheet-dialog"))
        assertTrue(isPremiumOfferUri("spotify:internal:on-demand-trial:opt-in-upsell:skip-next"))
        assertTrue(isPremiumOfferUri("spotify:internal:on-demand-trial/opt-in-upsell/skip-next"))
        assertTrue(isPremiumOfferUri("spotify:internal:on-demand-trial:plan-overview"))
        assertTrue(isPremiumOfferUri("spotify:internal:activate_premium_trial"))
        assertTrue(isPremiumOfferUri("spotify:trial_reminder"))
        assertTrue(isPremiumOfferUri("spotify:trial_reminder:spotify_free"))
        assertTrue(isPremiumOfferUri("spotify:start_trial_upsell"))
        assertTrue(isPremiumOfferUri("spotify:upsell:out_of_skips"))
        assertTrue(isPremiumOfferUri("spotify:internal:iap:upsell"))
        assertTrue(isPremiumOfferUri("spotify:internal:premium-offer:flavor-page"))
        assertTrue(isPremiumOfferUri("spotify:internal:cultural-moment:upsell"))
    }

    @Test
    fun keepsNormalRoutes() {
        assertFalse(isPremiumOfferUri("spotify:track:4uLU6hMCjMI75M1A2tKUQC"))
        assertFalse(isPremiumOfferUri("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"))
        assertFalse(isPremiumOfferUri("spotify:internal:premiumhub"))
        assertFalse(isPremiumOfferUri("spotify:internal:cultural-moment:hub"))
        assertFalse(isPremiumOfferUri("https://open.spotify.com/upsell"))
        assertFalse(isPremiumOfferUri("spotify:internal:preferences"))
    }
}
