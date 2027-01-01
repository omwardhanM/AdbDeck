package com.adbdeck.registry

import com.adbdeck.core.model.DeviceCategory
import com.adbdeck.core.model.DeviceProfile
import com.adbdeck.core.model.KeyGroup

object DeviceProfileClassifier {

    fun classifyProfile(
        model: String? = null,
        manufacturer: String? = null,
        brand: String? = null,
        productName: String? = null,
        friendlyName: String? = null
    ): DeviceProfile {
        val combined = listOfNotNull(model, manufacturer, brand, productName, friendlyName)
            .joinToString(" ")
            .lowercase()

        val modelUpper = model?.uppercase().orEmpty()
        return when {
            modelUpper.startsWith("JHS") ||
                "jio" in combined ||
                "reliance" in combined ||
                "uhdhybridstb" in combined -> DeviceProfile.JIO_STB

            "xstream" in combined || ("airtel" in combined && ("stb" in combined || "box" in combined)) ->
                DeviceProfile.AIRTEL_XSTREAM

            "stb" in combined || "set-top" in combined || "set top" in combined ||
                "binge" in combined || "dth" in combined || "hybrid" in combined ->
                DeviceProfile.OTHER_STB

            "google tv" in combined || "chromecast" in combined ->
                DeviceProfile.GOOGLE_TV

            else -> DeviceProfile.GENERIC_ANDROID_TV
        }
    }

    fun classifyCategory(
        profile: DeviceProfile,
        friendlyName: String? = null
    ): DeviceCategory {
        val lower = friendlyName?.lowercase().orEmpty()
        return when {
            profile == DeviceProfile.JIO_STB ||
                profile == DeviceProfile.AIRTEL_XSTREAM ||
                profile == DeviceProfile.OTHER_STB -> DeviceCategory.STB

            "chromecast" in lower || "shield" in lower || "mi box" in lower ||
                "stick" in lower || "streamer" in lower || "dongle" in lower ->
                DeviceCategory.STREAMING_BOX

            else -> DeviceCategory.TV
        }
    }

    /**
     * Pure-data recommended key group ordering per device profile (UI-agnostic:
     * contains no icons, colors, or layout widgets).
     */
    fun recommendedKeyGroups(profile: DeviceProfile): List<KeyGroup> = when (profile) {
        DeviceProfile.JIO_STB, DeviceProfile.AIRTEL_XSTREAM, DeviceProfile.OTHER_STB -> listOf(
            KeyGroup.POWER,
            KeyGroup.NAVIGATION,
            KeyGroup.VOLUME,
            KeyGroup.STB_CHANNELS,
            KeyGroup.DIGITS,
            KeyGroup.MEDIA,
            KeyGroup.STB_COLOR,
            KeyGroup.EDITING
        )
        DeviceProfile.GOOGLE_TV, DeviceProfile.GENERIC_ANDROID_TV -> listOf(
            KeyGroup.POWER,
            KeyGroup.NAVIGATION,
            KeyGroup.VOLUME,
            KeyGroup.MEDIA,
            KeyGroup.STB_CHANNELS,
            KeyGroup.DIGITS,
            KeyGroup.EDITING
        )
    }
}
