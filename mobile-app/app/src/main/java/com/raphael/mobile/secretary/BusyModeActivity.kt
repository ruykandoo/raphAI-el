package com.raphael.mobile.secretary

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.Switch
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.raphael.mobile.secretary.databinding.ActivityBusyModeBinding
import java.util.Calendar

class BusyModeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityBusyModeBinding
    private lateinit var prefs: SharedPreferences
    private lateinit var editor: SharedPreferences.Editor

    private var selectedReason = "Meeting"
    private var customReason = ""
    private var endTimeMillis: Long = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBusyModeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = getSharedPreferences("secretary_prefs", MODE_PRIVATE)
        editor = prefs.edit()

        // Restore current values
        val currentlyEnabled = prefs.getBoolean("busyEnabled", false)
        binding.switchBusy.isChecked = currentlyEnabled
        binding.textCurrentReason.text = prefs.getString("busyReason", "Not set")
        binding.textCurrentEnd.text = prefs.getString("busyEndTime", "Not set")

        // Reason spinner
        val reasons = arrayOf("Meeting", "Movie", "Other")
        val adapter = ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, reasons)
        binding.spinnerReason.adapter = adapter
        binding.spinnerReason.setSelection(0)

        binding.spinnerReason.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedReason = reasons[position]
                binding.editCustomReason.visibility = if (selectedReason == "Other") View.VISIBLE else View.GONE
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        // Custom reason visibility
        binding.editCustomReason.visibility = if (selectedReason == "Other") View.VISIBLE else View.GONE

        // End date & time picker
        binding.btnPickTime.setOnClickListener {
            val now = Calendar.getInstance()
            DatePickerDialog(this, { _, year, monthOfYear, dayOfMonth ->
                val cal = Calendar.getInstance()
                cal.set(Calendar.YEAR, year)
                cal.set(Calendar.MONTH, monthOfYear)
                cal.set(Calendar.DAY_OF_MONTH, dayOfMonth)
                cal.set(Calendar.HOUR_OF_DAY, now.get(Calendar.HOUR_OF_DAY))
                cal.set(Calendar.MINUTE, now.get(Calendar.MINUTE))
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)

                // Then pick time
                TimePickerDialog(this, { _, hourOfDay, minute ->
                    cal.set(Calendar.HOUR_OF_DAY, hourOfDay)
                    cal.set(Calendar.MINUTE, minute)
                    cal.set(Calendar.SECOND, 0)
                    cal.set(Calendar.MILLISECOND, 0)
                    if (cal.timeInMillis <= System.currentTimeMillis()) {
                        cal.add(Calendar.DAY_OF_YEAR, 1)
                    }
                    endTimeMillis = cal.timeInMillis
                    binding.textSelectedEnd.text = java.text.SimpleDateFormat("EEE, dd MMM hh:mm a", java.util.Locale.getDefault()).format(cal.time)
                }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), false).show()
            }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
        }

        // Save button
        binding.btnSave.setOnClickListener {
            saveBusyMode()
        }

        // Clear button
        binding.btnClear.setOnClickListener {
            clearBusyMode()
        }
    }

    private fun saveBusyMode() {
        val reasonToSave = when {
            selectedReason == "Other" -> {
                val custom = binding.editCustomReason.text.toString().trim()
                if (custom.isEmpty()) {
                    Toast.makeText(this, "Please enter a reason", Toast.LENGTH_SHORT).show()
                    return
                }
                custom
            }
            else -> selectedReason
        }

        if (endTimeMillis == 0L) {
            Toast.makeText(this, "Please pick an end time", Toast.LENGTH_SHORT).show()
            return
        }

        val endFormatted = java.text.SimpleDateFormat("EEE, dd MMM hh:mm a", java.util.Locale.getDefault()).format(endTimeMillis)

        editor.putBoolean("busyEnabled", true)
        editor.putString("busyReason", reasonToSave)
        editor.putString("busyEndTime", endFormatted)
        editor.putLong("busyEndTimeMillis", endTimeMillis)
        editor.apply()

        // Start call monitoring service
        val intent = Intent(this, CallMonitorService::class.java)
        intent.action = CallMonitorService.ACTION_START_MONITORING
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }

        Toast.makeText(this, "Busy mode enabled: $reasonToSave until $endFormatted", Toast.LENGTH_LONG).show()
        finish()
    }

    private fun clearBusyMode() {
        editor.putBoolean("busyEnabled", false)
        editor.remove("busyReason")
        editor.remove("busyEndTime")
        editor.remove("busyEndTimeMillis")
        editor.apply()

        // Stop call monitoring service
        val intent = Intent(this, CallMonitorService::class.java)
        intent.action = CallMonitorService.ACTION_STOP_MONITORING
        stopService(intent)

        Toast.makeText(this, "Busy mode disabled", Toast.LENGTH_SHORT).show()
        finish()
    }
}
