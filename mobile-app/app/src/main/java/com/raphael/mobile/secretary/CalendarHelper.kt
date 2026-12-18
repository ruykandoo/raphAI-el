package com.raphael.mobile.secretary

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import java.util.*
import java.util.concurrent.TimeUnit

/**
 * CalendarHelper uses Android's built-in CalendarContract provider.
 * This reads/writes the calendar that is already synced with your Google account
 * (Settings > Accounts > Google > Sync Calendar must be ON).
 * No OAuth / Google Cloud Console setup is needed.
 */
object CalendarHelper {

    /**
     * Returns upcoming events between now and `minutesFromNow` minutes.
     * Each entry: map with keys "title", "begin", "end".
     */
    fun getUpcomingEvents(context: Context, minutesFromNow: Long): List<Map<String, Any?>> {
        val cr: ContentResolver = context.contentResolver
        val now = System.currentTimeMillis()
        val end = now + TimeUnit.MINUTES.toMillis(minutesFromNow)

        val uri: Uri = Events.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .build()

        val projection = arrayOf(
            Events._ID,
            Events.TITLE,
            Events.DTSTART,
            Events.DTEND
        )

        val selection = "${Events.DTSTART} >= ? AND ${Events.DTSTART} < ?"
        val selectionArgs = arrayOf(now.toString(), end.toString())

        val cursor = cr.query(uri, projection, selection, selectionArgs, "${Events.DTSTART} ASC")
        val events = mutableListOf<Map<String, Any?>>()

        cursor?.use {
            while (it.moveToNext()) {
                val title = it.getString(it.getColumnIndexOrThrow(Events.TITLE))
                val start = it.getLong(it.getColumnIndexOrThrow(Events.DTSTART))
                val eventEnd = it.getLong(it.getColumnIndexOrThrow(Events.DTEND))
                events.add(mapOf(
                    "title" to title,
                    "begin" to start,
                    "end" to eventEnd
                ))
            }
        }

        return events
    }

    /**
     * Insert a callback event into the calendar (syncs to Google Calendar).
     */
    fun insertCallbackEvent(
        context: Context,
        title: String,
        description: String?,
        startMillis: Long,
        endMillis: Long
    ): Uri? {
        val cr: ContentResolver = context.contentResolver
        val values = ContentValues().apply {
            put(Events.TITLE, title)
            put(Events.DESCRIPTION, description)
            put(Events.DTSTART, startMillis)
            put(Events.DTEND, endMillis)
            put(Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        }

        return cr.insert(Events.CONTENT_URI, values)
    }

    /**
     * Helper to format a millisecond timestamp to a readable string.
     */
    fun formatTime(millis: Long): String {
        val sdf = java.text.SimpleDateFormat("EEE, dd MMM yyyy hh:mm a", java.util.Locale.getDefault())
        return sdf.format(Date(millis))
    }
}
