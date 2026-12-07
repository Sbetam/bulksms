package com.bulksms.app

import android.content.Context
import android.os.Build
import android.telephony.SmsManager

@Suppress("DEPRECATION")
fun smsManager(context: Context): SmsManager =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(SmsManager::class.java)
    } else {
        SmsManager.getDefault()
    }
