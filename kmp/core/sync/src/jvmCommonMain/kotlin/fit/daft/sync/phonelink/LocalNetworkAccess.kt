package fit.daft.sync.phonelink

/**
 * Android 17 (API 37) local network protection gating.
 * Direct Kotlin port of `LocalNetworkAccess.java`.
 */
object LocalNetworkAccess {
    const val PERMISSION: String = "android.permission.ACCESS_LOCAL_NETWORK"
    const val SINCE_SDK: Int = 37

    enum class Need {
        NOTHING,
        UNDECLARED,
        ASK,
    }

    fun enforced(deviceSdk: Int, targetSdk: Int): Boolean =
        deviceSdk >= SINCE_SDK && targetSdk >= SINCE_SDK

    fun declared(requestedPermissions: Array<String>?): Boolean {
        if (requestedPermissions == null) return false
        return requestedPermissions.any { it == PERMISSION }
    }

    fun need(
        deviceSdk: Int,
        targetSdk: Int,
        requestedPermissions: Array<String>?,
        granted: Boolean,
    ): Need {
        if (!enforced(deviceSdk, targetSdk)) return Need.NOTHING
        if (!declared(requestedPermissions)) return Need.UNDECLARED
        return if (granted) Need.NOTHING else Need.ASK
    }
}
