package bj.kudizy.pos.bridge

/**
 * System dialogs the bridge can ask the hosting screen to show. Implemented by the
 * Activity, the only component allowed to launch them.
 */
interface HostPrompts {
    /** Shows the Android permission dialog; returns true if every permission is granted. */
    suspend fun requestBluetoothPermissions(): Boolean

    /** Shows the "turn on Bluetooth" dialog; returns true if Bluetooth ends up on. */
    suspend fun requestEnableBluetooth(): Boolean
}
