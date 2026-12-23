package com.arpit.headphonebatterytracker.ui

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** System broadcasts the screens react to, so they don't have to poll. */
object SystemEvents {
    /** Sent by Android when any stream volume changes (not in the public SDK, but stable since Android 2). */
    private const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"

    /** Sent when a connected Bluetooth device reports a new battery level. */
    private const val BT_BATTERY_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"

    enum class Event { VOLUME, BLUETOOTH }

    /** Emits once per relevant broadcast while collected. */
    fun flow(context: Context): Flow<Event> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                trySend(if (intent.action == VOLUME_CHANGED) Event.VOLUME else Event.BLUETOOTH)
            }
        }
        val filter = IntentFilter().apply {
            addAction(VOLUME_CHANGED)
            addAction(BT_BATTERY_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }
}
