package com.raphael.mobile.secretary

import android.content.Context
import android.telephony.SmsManager
import java.util.concurrent.Executors

/**
 * SmsHelper sends SMS via the device's default SMS app / telephony layer.
 * Uses your Jio SIM. Standard SMS rates may apply.
 */
object SmsHelper {

    private val executor = Executors.newSingleThreadExecutor()

    fun sendSms(phoneNumber: String, message: String, callback: (success: Boolean) -> Unit) {
        executor.execute {
            try {
                val smsManager = SmsManager.getDefault()
                // SMS messages longer than ~160 chars are split automatically
                smsManager.sendTextMessage(phoneNumber, null, message, null, null)
                callback(true)
            } catch (e: Exception) {
                e.printStackTrace()
                callback(false)
            }
        }
    }
}
