package com.raphael.mobile.secretary

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.raphael.mobile.secretary.databinding.ActivityCalendarViewBinding
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

/**
 * CalendarViewActivity shows upcoming Google Calendar events inside the app.
 * No need to open an external calendar app — everything is integrated here.
 */
class CalendarViewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCalendarViewBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCalendarViewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Refresh button
        binding.btnRefresh.setOnClickListener {
            loadEvents()
        }

        // Done button
        binding.btnDone.setOnClickListener {
            finish()
        }

        // Load events on start
        loadEvents()
    }

    private fun loadEvents() {
        val events = CalendarHelper.getUpcomingEvents(this, 7 * 24 * 60) // next 7 days

        if (events.isEmpty()) {
            binding.textNoEvents.visibility = android.view.View.VISIBLE
            binding.listEvents.visibility = android.view.View.GONE
            return
        }

        binding.textNoEvents.visibility = android.view.View.GONE
        binding.listEvents.visibility = android.view.View.VISIBLE

        val sdf = SimpleDateFormat("EEE, dd MMM hh:mm a", Locale.getDefault())
        val items = mutableListOf<String>()

        for (event in events) {
            val title = event["title"] as? String ?: "Event"
            val startMillis = event["begin"] as? Long ?: 0L
            val dateTime = sdf.format(Date(startMillis))
            items.add("$dateTime — $title")
        }

        val adapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items)
        binding.listEvents.adapter = adapter
    }

    companion object {
        private const val TAG = "CalendarViewActivity"
    }
}
