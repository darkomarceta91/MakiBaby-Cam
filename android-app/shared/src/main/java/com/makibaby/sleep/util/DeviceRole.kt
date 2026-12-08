package com.makibaby.sleep.util

enum class DeviceRole(val wireValue: String) {
    CAMERA("CAMERA"),
    PARENT_MOBILE("PARENT_MOBILE"),
    PARENT_TV("PARENT_TV"),
    ADMIN("ADMIN");

    companion object {
        fun fromWire(raw: String?): DeviceRole? = when (raw?.trim()?.uppercase()) {
            "CAMERA" -> CAMERA
            "PARENT", "PARENT_MOBILE" -> PARENT_MOBILE
            "PARENT_TV", "TV" -> PARENT_TV
            "ADMIN" -> ADMIN
            else -> null
        }
    }
}
