package com.shieldra.protection

import android.app.admin.DeviceAdminInfo
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context

/**
 * Whether the owner has given SHIELDRA the device-admin powers its two sensors need.
 *
 * The app declares `<watch-login />` and `<force-lock />`, plus `<wipe-data />` for the owner's own
 * remote `/wipe` (P2-3): it can be told that an unlock attempt failed, it can close the screen after a
 * confirmed snatch (A-46), and — only as the device owner, under the platform's own rules — it can
 * carry out the owner's confirmed erase. It cannot reset the password, and it never reads what was
 * typed.
 * A denial is an ordinary state, not an error —
 * the failed-unlock guard simply stays off, the snatch lock reports `NEEDS_REGRANT`, and the rest of
 * protection keeps working.
 */
object LockGuardAdmin {
    fun component(context: Context): ComponentName =
        ComponentName(context.applicationContext, LockGuardReceiver::class.java)

    fun isGranted(context: Context): Boolean = runCatching {
        val manager = context.applicationContext.getSystemService(DevicePolicyManager::class.java)
            ?: return@runCatching false
        val admin = component(context)
        // P2-4 (owner decision 2026-12-09): an administrator granted before the watch-login
        // policy was declared keeps the role but not the sensor — isAdminActive alone would
        // call that "granted" while the Lock Guard hears nothing. Same question the
        // force-lock power asks in DeviceScreenLock.
        manager.isAdminActive(admin) &&
            manager.hasGrantedPolicy(admin, DeviceAdminInfo.USES_POLICY_WATCH_LOGIN)
    }.getOrDefault(false)
}
