package com.noslop.app

/**
 * NOSLOP_CLEARNET_BUILD_SWITCH_V1 — whether this build includes the clearnet aggregator: the feed
 * sources and public APIs, the background feed sync, the clearnet search, and the onboarding pages and
 * settings that only set the aggregator up.
 *
 * On unless the build sets NOSLOP_ENABLE_CLEARNET=false (environment variable or Gradle property), which
 * becomes BuildConfig.ENABLE_CLEARNET. [enabled] is a compile-time constant, as [HubFeature.enabled] is:
 * in a build without the aggregator every `if (!ClearnetFeature.enabled) return` gate makes what follows
 * dead code, so R8 drops the clearnet pipeline from the release APK.
 *
 * What stays in every build: the mesh, and the clearnet links that contacts share on it (their preview
 * and playback), with the settings that go with them (Media Quality, Route Clearnet via Tor, Fallback Web
 * Embeds, the Mesh Filters' incoming clearnet shares). The user's runtime switch (Settings → Content →
 * Clearnet Aggregator) is kept in the database, so a later build with the aggregator honours it.
 */
object ClearnetFeature {
    const val enabled: Boolean = BuildConfig.ENABLE_CLEARNET

    /**
     * Whether the aggregator runs: it is built in ([built]) and the user's stored switch is on or unset
     * ([userSetting], the `enable_aggregator` app setting).
     */
    fun aggregatorOn(userSetting: String?, built: Boolean = enabled): Boolean =
        built && (userSetting == null || userSetting == "true")
}
