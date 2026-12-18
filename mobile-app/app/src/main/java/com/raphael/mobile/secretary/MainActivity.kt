package com.raphael.mobile.secretary

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.CalendarContract
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import com.raphael.mobile.secretary.databinding.ActivityMainBinding
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    // Permission request codes
    private val RC_PERMISSIONS = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Start periodic reminder worker (15-min reminders)
        scheduleReminderWorker()

        // UI listeners
        binding.btnSetBusyMode.setOnClickListener {
            startActivity(Intent(this, BusyModeActivity::class.java))
        }

        binding.btnOpenCalendar.setOnClickListener {
            // Open integrated calendar view inside the app
            startActivity(Intent(this, CalendarViewActivity::class.java))
        }

        binding.btnRefresh.setOnClickListener {
            refreshBusyStatus()
        }

        // Initial permission check + UI refresh
        checkPermissionsAndRefresh()
    }

    private fun checkPermissionsAndRefresh() {
        val requiredPermissions = arrayOf(
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.POST_NOTIFICATIONS
        )

        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), RC_PERMISSIONS)
        } else {
            refreshBusyStatus()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == RC_PERMISSIONS) {
            refreshBusyStatus()
            if (grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
                Toast.makeText(
                    this,
                    "Some permissions are denied. Calendar reminders and SMS replies may not work.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshBusyStatus()
    }

    private fun refreshBusyStatus() {
        val prefs = getSharedPreferences("secretary_prefs", MODE_PRIVATE)
        val enabled = prefs.getBoolean("busyEnabled", false)
        val reason = prefs.getString("busyReason", "Busy")
        val endTime = prefs.getString("busyEndTime", "not set")

        binding.switchBusy.isChecked = enabled
        binding.textBusyReason.text = if (enabled) "Currently busy: $reason until $endTime" else "Not busy"
        binding.textBusyReason.visibility = if (enabled) {
            android.view.View.VISIBLE
        } else {
            android.view.View.GONE
        }

        // Update switch listener to open BusyModeActivity (toggle handled there)
        binding.switchBusy.setOnClickListener {
            startActivity(Intent(this, BusyModeActivity::class.java))
        }
    }

    private fun scheduleReminderWorker() {
        val reminderRequest = PeriodicWorkRequest.Builder(
            ReminderWorker::class.java,
            15, TimeUnit.MINUTES
        ).build()

        WorkManager.getInstance(this)
            .enqueueUniquePeriodicWork(
                "calendarReminder",
                ExistingPeriodicWorkPolicy.REPLACE,
                reminderRequest
            )
    }
}
