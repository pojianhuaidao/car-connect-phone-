package com.andrerinas.openheadunit.aap

/** What the framework says about this device's own access point. */
enum class SoftApState {
    /** An access point is running. */
    ENABLED,

    /** The framework is sure there is not one — off, still coming up, or failed. */
    NOT_ENABLED,

    /** Could not be asked. `getWifiApState()` is not public API and is blocked on some devices. */
    UNKNOWN
}
