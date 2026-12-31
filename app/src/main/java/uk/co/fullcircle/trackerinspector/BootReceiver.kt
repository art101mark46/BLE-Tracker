package uk.co.fullcircle.trackerinspector

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import org.json.JSONArray

/** Only restart monitoring for a user who explicitly opted in and has saved trackers. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val p=context.getSharedPreferences("saved_trackers_v1",Context.MODE_PRIVATE)
        if (!p.getBoolean("resumeAfterBoot",false) || p.getBoolean("paused",false)) return
        val count=try { JSONArray(p.getString("tags","[]") ?: "[]").length() } catch (_:Exception) { 0 }
        if(count==0) return
        fun has(permission:String)=context.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED
        if(!has(Manifest.permission.ACCESS_FINE_LOCATION)) return
        if(Build.VERSION.SDK_INT>=31 && (!has(Manifest.permission.BLUETOOTH_SCAN) || !has(Manifest.permission.BLUETOOTH_CONNECT))) return
        try {
            context.startForegroundService(Intent(context,TrackerService::class.java).setAction(Intent.ACTION_BOOT_COMPLETED))
        } catch(e:Exception) {
            Log.w("BLE-Tracker","Boot monitoring deferred until app opens",e)
        }
    }
}
