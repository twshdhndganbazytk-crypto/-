package com.example.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.local.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || 
            intent.action == Intent.ACTION_TIMEZONE_CHANGED || 
            intent.action == Intent.ACTION_DATE_CHANGED) {
            
            val db = AppDatabase.getInstance(context)
            val scheduler = ReminderScheduler(context)
            
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val reminders = db.reminderDao().getAllOnce()
                    for (rem in reminders) {
                        if (rem.isEnabled) {
                            val tag = "${rem.targetType}_${rem.targetId}"
                            if (rem.isRepeatingDaily) {
                                scheduler.scheduleDailyReminder(
                                    uniqueTag = tag,
                                    notificationId = rem.id.toInt(),
                                    title = rem.title,
                                    message = rem.message,
                                    hour = rem.hour,
                                    minute = rem.minute
                                )
                            } else {
                                scheduler.scheduleOneTimeReminder(
                                    uniqueTag = tag,
                                    notificationId = rem.id.toInt(),
                                    title = rem.title,
                                    message = rem.message,
                                    epochDay = rem.epochDay,
                                    hour = rem.hour,
                                    minute = rem.minute
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }
}
