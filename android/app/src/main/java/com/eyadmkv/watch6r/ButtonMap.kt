package com.eyadmkv.watch6r

import com.eyadmkv.watch6r.Protocol.WatchEvent

/** What a watch control can do on the phone. */
enum class PhoneAction(val label: String) {
    PLAY_PAUSE("Play / pause"), NEXT("Next track"), PREVIOUS("Previous track"),
    VOLUME_UP("Volume up"), VOLUME_DOWN("Volume down"), TORCH("Flashlight on / off"),
    RING("Ring this phone"), STOP_RING("Stop ringing"), SILENT("Do Not Disturb on / off"),
    CAMERA_NOTICE("Show camera notice"), OPEN_APP("Open an app"), WEB_LINK("Call a web link"), NOTHING("Do nothing"),
}

/** An action plus its argument (a package name or a URL), stored as "ACTION|argument". */
data class Mapping(val action: PhoneAction, val arg: String = "") {
    fun encode() = "${action.name}|$arg"

    companion object {
        fun decode(s: String?, fallback: Mapping): Mapping {
            val action = PhoneAction.values().firstOrNull { it.name == s?.substringBefore('|') } ?: return fallback
            return Mapping(action, s!!.substringAfter('|', ""))
        }
    }
}

object ButtonMap {
    fun label(e: WatchEvent) = when (e) {
        WatchEvent.PLAY_PAUSE -> "Music: play"
        WatchEvent.NEXT_TRACK -> "Music: next"
        WatchEvent.PREVIOUS_TRACK -> "Music: previous"
        WatchEvent.VOLUME_UP -> "Music: volume +"
        WatchEvent.VOLUME_DOWN -> "Music: volume -"
        WatchEvent.REMOTE_CAMERA -> "Camera shutter"
        WatchEvent.FIND_PHONE -> "Find phone"
        WatchEvent.STOP_FIND_PHONE -> "Stop finding"
    }

    /** What each control did before remapping existed. [mediaOn] is the old "control phone media" switch. */
    fun default(e: WatchEvent, mediaOn: Boolean = true): Mapping {
        fun media(a: PhoneAction) = Mapping(if (mediaOn) a else PhoneAction.NOTHING)
        return when (e) {
            WatchEvent.PLAY_PAUSE -> media(PhoneAction.PLAY_PAUSE)
            WatchEvent.NEXT_TRACK -> media(PhoneAction.NEXT)
            WatchEvent.PREVIOUS_TRACK -> media(PhoneAction.PREVIOUS)
            WatchEvent.VOLUME_UP -> media(PhoneAction.VOLUME_UP)
            WatchEvent.VOLUME_DOWN -> media(PhoneAction.VOLUME_DOWN)
            WatchEvent.REMOTE_CAMERA -> Mapping(PhoneAction.CAMERA_NOTICE)
            WatchEvent.FIND_PHONE -> Mapping(PhoneAction.RING)
            WatchEvent.STOP_FIND_PHONE -> Mapping(PhoneAction.STOP_RING)
        }
    }

    fun isValidLink(url: String): Boolean =
        runCatching { java.net.URI(url).let { it.scheme == "https" && !it.host.isNullOrBlank() } }.getOrDefault(false)
}
