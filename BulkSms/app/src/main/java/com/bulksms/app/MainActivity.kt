package com.bulksms.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton

class MainActivity : AppCompatActivity() {

    private lateinit var etNumbers: EditText
    private lateinit var etCountry: EditText
    private lateinit var etDelay: EditText
    private lateinit var etMessage: EditText
    private lateinit var tvCount: TextView
    private lateinit var tvMsgInfo: TextView
    private lateinit var tvProgress: TextView
    private lateinit var tvLog: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnSend: MaterialButton
    private lateinit var btnStop: MaterialButton
    private lateinit var btnClear: MaterialButton

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasSendSms()) startCampaign() else toast(R.string.perm_denied)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etNumbers = findViewById(R.id.etNumbers)
        etCountry = findViewById(R.id.etCountry)
        etDelay = findViewById(R.id.etDelay)
        etMessage = findViewById(R.id.etMessage)
        tvCount = findViewById(R.id.tvCount)
        tvMsgInfo = findViewById(R.id.tvMsgInfo)
        tvProgress = findViewById(R.id.tvProgress)
        tvLog = findViewById(R.id.tvLog)
        progress = findViewById(R.id.progress)
        btnSend = findViewById(R.id.btnSend)
        btnStop = findViewById(R.id.btnStop)
        btnClear = findViewById(R.id.btnClear)

        etNumbers.doAfterTextChanged { updateInfo() }
        etCountry.doAfterTextChanged { updateInfo() }
        etMessage.doAfterTextChanged { updateInfo() }

        btnClear.setOnClickListener { etNumbers.setText("") }
        btnSend.setOnClickListener { onSendClicked() }
        btnStop.setOnClickListener {
            startService(
                Intent(this, SmsSendService::class.java).setAction(SmsSendService.ACTION_STOP)
            )
        }

        updateInfo()
    }

    override fun onStart() {
        super.onStart()
        CampaignState.listener = { render() }
        render()
    }

    override fun onStop() {
        CampaignState.listener = null
        super.onStop()
    }

    private fun currentNumbers(): List<String> =
        PhoneParser.parse(etNumbers.text.toString(), etCountry.text.toString())
            .valid.take(PhoneParser.MAX_PER_CAMPAIGN)

    private fun updateInfo() {
        val max = PhoneParser.MAX_PER_CAMPAIGN
        val r = PhoneParser.parse(etNumbers.text.toString(), etCountry.text.toString())
        val shown = minOf(r.valid.size, max)

        val sb = StringBuilder(getString(R.string.count_fmt, shown, max))
        if (r.valid.size > max) {
            sb.append('\n').append(getString(R.string.over_limit, r.valid.size - max, max))
        }
        if (r.invalidCount > 0) {
            sb.append('\n').append(getString(R.string.invalid_count, r.invalidCount))
        }
        if (r.duplicateCount > 0) {
            sb.append('\n').append(getString(R.string.duplicate_count, r.duplicateCount))
        }
        tvCount.text = sb

        val text = etMessage.text.toString()
        tvMsgInfo.text = if (text.isEmpty()) {
            ""
        } else {
            val parts = try {
                smsManager(this).divideMessage(text).size
            } catch (e: Exception) {
                1
            }
            getString(R.string.msg_info, text.length, parts, parts * shown)
        }
    }

    private fun onSendClicked() {
        val list = currentNumbers()
        if (list.isEmpty()) {
            toast(R.string.err_no_numbers)
            return
        }
        if (etMessage.text.toString().isBlank()) {
            toast(R.string.err_no_message)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.confirm_title)
            .setMessage(getString(R.string.confirm_msg, list.size))
            .setPositiveButton(R.string.start) { _, _ -> ensurePermissionsThenStart() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun hasSendSms() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) ==
            PackageManager.PERMISSION_GRANTED

    private fun ensurePermissionsThenStart() {
        val needed = mutableListOf<String>()
        if (!hasSendSms()) needed.add(Manifest.permission.SEND_SMS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) startCampaign() else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun startCampaign() {
        if (CampaignState.running) return
        val list = currentNumbers()
        val message = etMessage.text.toString().trim()
        if (list.isEmpty() || message.isEmpty()) return

        val delaySec = (etDelay.text.toString().toLongOrNull() ?: 3L).coerceIn(1L, 60L)

        CampaignState.begin(list.size)
        val intent = Intent(this, SmsSendService::class.java)
            .setAction(SmsSendService.ACTION_START)
            .putStringArrayListExtra(SmsSendService.EXTRA_NUMBERS, ArrayList(list))
            .putExtra(SmsSendService.EXTRA_MESSAGE, message)
            .putExtra(SmsSendService.EXTRA_DELAY_MS, delaySec * 1000L)
        ContextCompat.startForegroundService(this, intent)
        render()
    }

    private fun render() {
        val s = CampaignState
        progress.visibility = if (s.total > 0) View.VISIBLE else View.GONE
        progress.max = maxOf(s.total, 1)
        progress.progress = s.done
        tvProgress.text = if (s.total > 0) {
            getString(R.string.progress_fmt, s.done, s.total, s.sent, s.failed)
        } else {
            ""
        }
        tvLog.text = s.lines.joinToString("\n")

        btnSend.isEnabled = !s.running
        btnStop.isEnabled = s.running
        val inputs: List<View> = listOf(etNumbers, etCountry, etDelay, etMessage, btnClear)
        inputs.forEach { it.isEnabled = !s.running }
    }

    private fun toast(@StringRes id: Int) =
        Toast.makeText(this, id, Toast.LENGTH_LONG).show()
}
