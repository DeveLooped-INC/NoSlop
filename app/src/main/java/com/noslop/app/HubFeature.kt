package com.noslop.app

/**
 * NOSLOP_HUB_BUILD_SWITCH_V1 — whether this build includes the HAI-Net HUB page and its functions.
 *
 * Off unless the build sets NOSLOP_ENABLE_HUB=true (environment variable or Gradle property), which
 * becomes BuildConfig.ENABLE_HUB. When off, [NoSlopRepository.getAppSetting] answers null for
 * [STATUS_KEY], so every Hub path acts as if no Hub were linked, and the UI leaves the HUB out.
 *
 * NOSLOP_HUB_COMPILE_TIME_V1: [enabled] is a compile-time constant. In a build without the HUB, every
 * `if (HubFeature.enabled)` branch is dead code, and the Hub's network paths (HubClient's requests, the
 * SSH installer, the daily Hub sync) return at their first line, so R8 strips what lies behind them
 * from the release APK. Tests run with the value their build has; [hidesSetting] takes the switch as an
 * argument so the gate can be tested both ways.
 */
object HubFeature {
    const val STATUS_KEY = "hub_deployment_status"

    const val enabled: Boolean = BuildConfig.ENABLE_HUB

    /** True when [key] must read as unset because this build has no HUB (the stored value is kept). */
    fun hidesSetting(key: String, hubBuilt: Boolean = enabled): Boolean = key == STATUS_KEY && !hubBuilt

    /**
     * NOSLOP_HUB_QR_SESSION_ID_V1 — the Hub issues QR login session ids as UUID v4 strings (hai:
     * `Uuid::new_v4()`, in both hainet-core and hainet-portal). Our identity key signs the session id as it
     * is, with no label, so anything else is refused: an arbitrary string could equal a mesh payload (a
     * comment, a reaction) and the signature would then be valid for that payload.
     */
    private val SESSION_ID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")

    fun isHubSessionId(value: String): Boolean = SESSION_ID.matches(value)
}
