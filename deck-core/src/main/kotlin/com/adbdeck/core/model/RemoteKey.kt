package com.adbdeck.core.model

/**
 * Pure-Kotlin Android keycode definitions (AOSP `android.view.KeyEvent` constants)
 * covering Android TV and Set-Top Box controls including Jio STBs.
 */
enum class RemoteKey(val code: Int, val group: KeyGroup) {
    // Navigation
    DPAD_UP(19, KeyGroup.NAVIGATION),
    DPAD_DOWN(20, KeyGroup.NAVIGATION),
    DPAD_LEFT(21, KeyGroup.NAVIGATION),
    DPAD_RIGHT(22, KeyGroup.NAVIGATION),
    DPAD_CENTER(23, KeyGroup.NAVIGATION),
    BACK(4, KeyGroup.NAVIGATION),
    HOME(3, KeyGroup.NAVIGATION),
    MENU(82, KeyGroup.NAVIGATION),
    APP_SWITCH(187, KeyGroup.NAVIGATION),
    ALL_APPS(284, KeyGroup.NAVIGATION),
    SETTINGS(176, KeyGroup.NAVIGATION),
    SEARCH(84, KeyGroup.NAVIGATION),
    VOICE_ASSIST(231, KeyGroup.NAVIGATION),

    // Power
    POWER(26, KeyGroup.POWER),
    SLEEP(223, KeyGroup.POWER),
    WAKEUP(224, KeyGroup.POWER),

    // Volume
    VOLUME_UP(24, KeyGroup.VOLUME),
    VOLUME_DOWN(25, KeyGroup.VOLUME),
    VOLUME_MUTE(164, KeyGroup.VOLUME),

    // Channels & STB
    CHANNEL_UP(166, KeyGroup.STB_CHANNELS),
    CHANNEL_DOWN(167, KeyGroup.STB_CHANNELS),
    LAST_CHANNEL(229, KeyGroup.STB_CHANNELS),
    TV(170, KeyGroup.STB_CHANNELS),
    GUIDE(172, KeyGroup.STB_CHANNELS),
    INFO(165, KeyGroup.STB_CHANNELS),
    CAPTIONS(175, KeyGroup.STB_CHANNELS),
    PROG_RED(183, KeyGroup.STB_COLOR),
    PROG_GREEN(184, KeyGroup.STB_COLOR),
    PROG_YELLOW(185, KeyGroup.STB_COLOR),
    PROG_BLUE(186, KeyGroup.STB_COLOR),

    // Digits
    DIGIT_0(7, KeyGroup.DIGITS),
    DIGIT_1(8, KeyGroup.DIGITS),
    DIGIT_2(9, KeyGroup.DIGITS),
    DIGIT_3(10, KeyGroup.DIGITS),
    DIGIT_4(11, KeyGroup.DIGITS),
    DIGIT_5(12, KeyGroup.DIGITS),
    DIGIT_6(13, KeyGroup.DIGITS),
    DIGIT_7(14, KeyGroup.DIGITS),
    DIGIT_8(15, KeyGroup.DIGITS),
    DIGIT_9(16, KeyGroup.DIGITS),
    STAR(17, KeyGroup.DIGITS),
    POUND(18, KeyGroup.DIGITS),

    // Media
    MEDIA_PLAY_PAUSE(85, KeyGroup.MEDIA),
    MEDIA_PLAY(126, KeyGroup.MEDIA),
    MEDIA_PAUSE(127, KeyGroup.MEDIA),
    MEDIA_STOP(86, KeyGroup.MEDIA),
    MEDIA_REWIND(89, KeyGroup.MEDIA),
    MEDIA_FAST_FORWARD(90, KeyGroup.MEDIA),
    MEDIA_NEXT(87, KeyGroup.MEDIA),
    MEDIA_PREVIOUS(88, KeyGroup.MEDIA),

    // Editing
    ENTER(66, KeyGroup.EDITING),
    DEL(67, KeyGroup.EDITING),
    FORWARD_DEL(112, KeyGroup.EDITING),
    SPACE(62, KeyGroup.EDITING),
    TAB(61, KeyGroup.EDITING),
    ESCAPE(111, KeyGroup.EDITING),
    MOVE_HOME(122, KeyGroup.EDITING),
    MOVE_END(123, KeyGroup.EDITING);

    val isRepeatable: Boolean
        get() = when (this) {
            DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT,
            VOLUME_UP, VOLUME_DOWN,
            CHANNEL_UP, CHANNEL_DOWN,
            MEDIA_REWIND, MEDIA_FAST_FORWARD,
            DEL, FORWARD_DEL -> true
            else -> false
        }

    val isCoalescible: Boolean
        get() = when (this) {
            DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT,
            VOLUME_UP, VOLUME_DOWN,
            CHANNEL_UP, CHANNEL_DOWN,
            DEL, FORWARD_DEL -> true
            else -> false
        }

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun fromCode(code: Int): RemoteKey? = byCode[code]
    }
}

enum class KeyGroup {
    NAVIGATION,
    POWER,
    VOLUME,
    STB_CHANNELS,
    STB_COLOR,
    DIGITS,
    MEDIA,
    EDITING
}

sealed interface KeyInput {
    val code: Int

    data class Standard(val key: RemoteKey) : KeyInput {
        override val code: Int get() = key.code
    }

    data class Raw(override val code: Int) : KeyInput {
        init {
            require(code > 0) { "Key code must be > 0, got $code" }
        }
    }
}

enum class PressMode {
    TAP,
    LONG_PRESS
}

enum class PowerState {
    UNKNOWN,
    AWAKE,
    ASLEEP,
    DOZING
}
