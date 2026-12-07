package com.bulksms.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * خدمة أمامية ترسل الحملة رسالة برسالة، وتنتظر تأكيد النظام لكل رسالة
 * قبل الانتقال للتي بعدها، مع فاصل زمني بين الرسائل.
 */
class SmsSendService : Service() {

    companion object {
        const val ACTION_START = "com.bulksms.app.START"
        const val ACTION_STOP = "com.bulksms.app.STOP"
        const val ACTION_SENT = "com.bulksms.app.SMS_SENT"
        const val EXTRA_NUMBERS = "numbers"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_DELAY_MS = "delay_ms"
        const val EXTRA_INDEX = "index"

        private const val CHANNEL_ID = "campaign"
        private const val NOTIF_ID = 1
        private const val NOTIF_DONE_ID = 2
    }

    private class Pending(parts: Int) {
        val latch = CountDownLatch(parts)
        @Volatile
        var error: String? = null
    }

    private val pending = ConcurrentHashMap<Int, Pending>()

    @Volatile
    private var cancelled = false
    private var worker: Thread? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val index = intent.getIntExtra(EXTRA_INDEX, -1)
            val p = pending[index] ?: return
            if (resultCode != Activity.RESULT_OK && p.error == null) {
                p.error = describe(resultCode)
            }
            p.latch.countDown()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        ContextCompat.registerReceiver(
            this,
            receiver,
            IntentFilter(ACTION_SENT),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onDestroy() {
        cancelled = true
        worker?.interrupt()
        unregisterReceiver(receiver)
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startCampaign(intent)
            ACTION_STOP -> {
                if (worker == null) {
                    stopSelf()
                } else {
                    cancelled = true
                    worker?.interrupt()
                }
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCampaign(intent: Intent) {
        val numbers = intent.getStringArrayListExtra(EXTRA_NUMBERS) ?: arrayListOf()
        val message = intent.getStringExtra(EXTRA_MESSAGE).orEmpty()
        val delayMs = intent.getLongExtra(EXTRA_DELAY_MS, 3000L)

        // يجب استدعاؤها خلال ثوانٍ من startForegroundService
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            buildNotification(getString(R.string.notif_progress, 0, numbers.size), 0, numbers.size),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )

        if (worker != null) return
        if (numbers.isEmpty() || message.isEmpty()) {
            CampaignState.update { running = false }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        cancelled = false
        worker = Thread({ runCampaign(numbers, message, delayMs) }, "sms-campaign").also { it.start() }
    }

    private fun runCampaign(numbers: List<String>, message: String, delayMs: Long) {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bulksms:campaign")
        lock.acquire(60 * 60 * 1000L)

        var okCount = 0
        var failCount = 0
        var stopped = false

        try {
            val sms = smsManager(this)
            for ((i, number) in numbers.withIndex()) {
                if (cancelled) {
                    stopped = true
                    break
                }
                val error = sendOne(sms, i, number, message)
                if (error == null) okCount++ else failCount++

                val line = if (error == null) "✓ $number" else "✗ $number ($error)"
                CampaignState.update {
                    done++
                    if (error == null) sent++ else failed++
                    lines.add(line)
                }
                notify(
                    NOTIF_ID,
                    buildNotification(
                        getString(R.string.notif_progress, i + 1, numbers.size),
                        i + 1,
                        numbers.size
                    )
                )
                if (i < numbers.lastIndex) Thread.sleep(delayMs)
            }
        } catch (e: InterruptedException) {
            stopped = true
        } finally {
            if (lock.isHeld) lock.release()
        }

        val summary = getString(if (stopped) R.string.log_stopped else R.string.log_done)
        CampaignState.update {
            running = false
            lines.add(summary)
        }
        notify(NOTIF_DONE_ID, buildDoneNotification(okCount, failCount))

        Handler(Looper.getMainLooper()).post {
            worker = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** يرسل رسالة واحدة وينتظر تأكيد النظام. يرجع null عند النجاح أو نص الخطأ. */
    private fun sendOne(sms: SmsManager, index: Int, number: String, text: String): String? {
        val parts = try {
            sms.divideMessage(text)
        } catch (e: Exception) {
            return e.message ?: getString(R.string.err_unknown)
        }
        val p = Pending(parts.size)
        pending[index] = p
        try {
            val intents = ArrayList<PendingIntent>(parts.size)
            for (j in parts.indices) {
                val i = Intent(ACTION_SENT)
                    .setPackage(packageName)
                    .putExtra(EXTRA_INDEX, index)
                intents.add(
                    PendingIntent.getBroadcast(
                        this,
                        (index shl 8) or j,
                        i,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
            }
            if (parts.size == 1) {
                sms.sendTextMessage(number, null, text, intents[0], null)
            } else {
                sms.sendMultipartTextMessage(number, null, parts, intents, null)
            }
            val finished = p.latch.await(60, TimeUnit.SECONDS)
            return if (finished) p.error else getString(R.string.err_timeout)
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            return e.message ?: getString(R.string.err_unknown)
        } finally {
            pending.remove(index)
        }
    }

    private fun describe(code: Int): String = when (code) {
        SmsManager.RESULT_ERROR_GENERIC_FAILURE -> getString(R.string.err_generic)
        SmsManager.RESULT_ERROR_NO_SERVICE -> getString(R.string.err_no_service)
        SmsManager.RESULT_ERROR_RADIO_OFF -> getString(R.string.err_radio_off)
        SmsManager.RESULT_ERROR_NULL_PDU -> getString(R.string.err_null_pdu)
        else -> getString(R.string.err_code, code)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String, done: Int, total: Int): Notification {
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, SmsSendService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setProgress(total, done, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.btn_stop), stop)
            .build()
    }

    private fun buildDoneNotification(ok: Int, failed: Int): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(getString(R.string.notif_done_title))
            .setContentText(getString(R.string.notif_done_text, ok, failed))
            .setAutoCancel(true)
            .build()

    private fun notify(id: Int, notification: Notification) {
        getSystemService(NotificationManager::class.java).notify(id, notification)
    }
}
