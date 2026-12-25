package com.nrcm.attendance

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar
import org.json.JSONObject

/**
 * Auto refresh: 9:30 AM to 4:00 PM, every 30 minutes, PLUS one check
 * 10 minutes before and 10 minutes after every slot (11:00 -> 10:50, 11:00, 11:10).
 * On each tick the app fetches attendance from the portal BY ITSELF,
 * compares it with the previous snapshot and posts a notification for
 * every period that is newly marked absent.
 */
object AutoRefresh {
    const val ACTION_TICK = "com.nrcm.attendance.ACTION_TICK"

    fun scheduleNext(ctx: Context) {
        val alarm = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(ctx, RefreshReceiver::class.java).setAction(ACTION_TICK)
        val pi = PendingIntent.getBroadcast(
            ctx, 1001, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val t = nextSlotMillis()
        // Exact alarms need a special permission on Android 12+ — never crash for it:
        // use exact alarms when allowed, otherwise a gently inexact one.
        try {
            if (Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()) {
                alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            } else {
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            }
        } catch (e: Exception) {
            try {
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            } catch (_: Exception) {
            }
        }
    }

    private val HOLIDAYS = setOf("01-01", "01-26", "08-15", "10-02", "12-25")

    /** Sundays and the app's holiday list are skipped by auto refresh. */
    fun isSkippedDay(c: Calendar): Boolean {
        if (c.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY) return true
        val key = String.format("%02d-%02d", c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
        return key in HOLIDAYS
    }

    private fun nextSlotMillis(): Long {
        val now = Calendar.getInstance()
        val mins = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        var day = 0
        while (day < 8) {
            val t = Calendar.getInstance()
            t.add(Calendar.DAY_OF_YEAR, day)
            t.set(Calendar.SECOND, 0)
            t.set(Calendar.MILLISECOND, 0)
            if (!isSkippedDay(t)) {
                // every 30-min slot from 9:30 AM to 4:00 PM, plus a check
                // 10 minutes BEFORE and 10 minutes AFTER each slot
                // (11:00 -> 10:50, 11:00, 11:10)
                val checks = sortedSetOf<Int>()
                var m = 9 * 60 + 30
                while (m <= 16 * 60) {
                    checks.add(m - 10)
                    checks.add(m)
                    checks.add(m + 10)
                    m += 30
                }
                for (c in checks) {
                    if (day > 0 || c > mins) {
                        t.set(Calendar.HOUR_OF_DAY, c / 60)
                        t.set(Calendar.MINUTE, c % 60)
                        return t.timeInMillis
                    }
                }
            }
            day++
        }
        return System.currentTimeMillis() + 24 * 3600 * 1000L
    }

    /**
     * Compares fresh data with the stored snapshot and returns the newly
     * marked absent periods as "P3 · 02-12-2026". First run only stores a
     * baseline (no notification storm).
     */
    fun diffSnapshot(ctx: Context, data: JSONObject): List<String> {
        val prefs = ctx.getSharedPreferences("nrcm_auto", Context.MODE_PRIVATE)
        val oldJson = prefs.getString("snapshot", null)

        val newMap = LinkedHashMap<String, String>()
        val days = data.optJSONArray("days") ?: return emptyList()
        for (i in 0 until days.length()) {
            val d = days.getJSONObject(i)
            val ps = d.optJSONArray("periods") ?: continue
            val sb = StringBuilder()
            for (j in 0 until ps.length()) sb.append(ps.optString(j, "-"))
            newMap[d.optString("date", "")] = sb.toString()
        }

        val oldMap = mutableMapOf<String, String>()
        if (oldJson != null) {
            try {
                val o = JSONObject(oldJson)
                for (k in o.keys()) oldMap[k] = o.optString(k)
            } catch (e: Exception) {
            }
        }

        val found = mutableListOf<String>()
        if (oldJson != null) {
            for ((date, pat) in newMap) {
                val oldPat = oldMap[date] ?: ""
                for (i in pat.indices) {
                    if (pat[i] == 'A' && oldPat.getOrNull(i) != 'A') {
                        found.add("P" + (i + 1) + " \u00b7 " + date)
                    }
                }
            }
        }

        val store = JSONObject()
        for ((k, v) in newMap) store.put(k, v)
        prefs.edit().putString("snapshot", store.toString()).apply()
        return found
    }

    fun notifyAbsences(ctx: Context, items: List<String>) {
        if (items.isEmpty()) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(
                    "attendance", "Attendance alerts", NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val text = "You are marked absent in " + items.joinToString(", ") + "."
        val n = Notification.Builder(ctx, "attendance")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Marked absent")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        nm.notify(items.hashCode(), n)
    }
}

/** Receives the 30-minute ticks and boot events. */
class RefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            AutoRefresh.scheduleNext(context)
            return
        }
        if (action != AutoRefresh.ACTION_TICK) return
        if (AutoRefresh.isSkippedDay(Calendar.getInstance())) {   // Sunday / holiday
            AutoRefresh.scheduleNext(context)
            return
        }

        val pending = goAsync()
        Thread {
            try {
                PortalClient.restoreCookies(context)
                val data = try {
                    PortalClient().fetchAttendance()
                } catch (e: Exception) {
                    null
                }
                if (data != null) {
                    val items = AutoRefresh.diffSnapshot(context, data)
                    AutoRefresh.notifyAbsences(context, items)
                    MainActivity.pokeAutoRefresh(data)   // update the UI if the app is open
                }
            } catch (e: Exception) {
                // never crash from a background tick
            } finally {
                AutoRefresh.scheduleNext(context)
                pending.finish()
            }
        }.start()
    }
}
