package com.raphael.ondevice

import android.content.Context
import android.provider.CalendarContract
import android.telephony.SmsManager
import android.util.Log
import kotlinx.coroutines.*
import org.json.JSONObject

/**
 * Function Registry - exposes device capabilities as LLM-callable functions
 */
class FunctionRegistry(
    private val context: Context,
    private val daemonRpc: DaemonRpcClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val functions = mutableMapOf<String, Function>()

    init {
        registerDefaults()
    }

    private fun registerDefaults() {
        // Calendar functions
        register(Function(
            name = "get_calendar_events",
            description = "Get upcoming calendar events",
            parameters = """{"type": "object", "properties": {"days_ahead": {"type": "integer", "default": 7}}, "required": []}""",
            handler = { args -> getCalendarEvents(args.getInt("days_ahead", 7)) }
        ))

        register(Function(
            name = "create_calendar_event",
            description = "Create a new calendar event",
            parameters = """{"type": "object", "properties": {"title": {"type": "string"}, "start_time": {"type": "string", "format": "date-time"}, "end_time": {"type": "string", "format": "date-time"}, "description": {"type": "string"}}, "required": ["title", "start_time", "end_time"]}""",
            handler = { args -> createCalendarEvent(args) }
        ))

        // SMS functions
        register(Function(
            name = "send_sms",
            description = "Send an SMS message",
            parameters = """{"type": "object", "properties": {"phone": {"type": "string"}, "message": {"type": "string"}}, "required": ["phone", "message"]}""",
            handler = { args -> sendSms(args.getString("phone"), args.getString("message")) }
        ))

        // Daemon RPC functions
        register(Function(
            name = "wake_on_lan",
            description = "Send Wake-on-LAN magic packet to workstation",
            parameters = """{"type": "object", "properties": {}}""",
            handler = { daemonRpc.wol().result ?: "Failed" }
        ))

        register(Function(
            name = "unlock_screen",
            description = "Unlock the workstation screen",
            parameters = """{"type": "object", "properties": {}}""",
            handler = { daemonRpc.unlock().result ?: "Failed" }
        ))

        register(Function(
            name = "get_system_stats",
            description = "Get workstation system stats (uptime, load, etc.)",
            parameters = """{"type": "object", "properties": {}}""",
            handler = { daemonRpc.stats().result ?: "Failed" }
        ))

        register(Function(
            name = "list_applications",
            description = "List installed applications on workstation",
            parameters = """{"type": "object", "properties": {}}""",
            handler = { daemonRpc.apps().result ?: "Failed" }
        ))
    }

    fun register(function: Function) {
        functions[function.name] = function
    }

    fun getAvailableFunctions(): List<LlmEngine.FunctionDef> = functions.values.map { f ->
        LlmEngine.FunctionDef(f.name, f.description, f.parameters)
    }

    /** Execute function by name with JSON arguments */
    suspend fun execute(name: String, argsJson: String): String = withContext(Dispatchers.IO) {
        val func = functions[name] ?: return@withContext "Function not found: $name"
        try {
            val args = JSONObject(argsJson)
            return@withContext func.handler(args)
        } catch (e: Exception) {
            Log.e("FunctionRegistry", "Error executing $name", e)
            "Error: ${e.message}"
        }
    }

    // --- Calendar ---
    private suspend fun getCalendarEvents(daysAhead: Int): String = withContext(Dispatchers.IO) {
        val projection = arrayOf(
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.DESCRIPTION,
            CalendarContract.Events.EVENT_LOCATION
        )

        val startMillis = System.currentTimeMillis()
        val endMillis = startMillis + daysAhead * 24L * 60 * 60 * 1000

        val selection = "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?"
        val selectionArgs = arrayOf(startMillis.toString(), endMillis.toString())

        val cursor = context.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            "${CalendarContract.Events.DTSTART} ASC"
        )

        val events = mutableListOf<JSONObject>()
        cursor?.use { c ->
            while (c.moveToNext()) {
                val obj = JSONObject().apply {
                    put("title", c.getString(0))
                    put("start", c.getLong(1))
                    put("end", c.getLong(2))
                    put("description", c.getString(3))
                    put("location", c.getString(4))
                }
                events.add(obj)
            }
        }

        JSONObject().put("events", events).toString()
    }

    private suspend fun createCalendarEvent(args: JSONObject): String = withContext(Dispatchers.IO) {
        val values = android.content.ContentValues().apply {
            put(CalendarContract.Events.TITLE, args.getString("title"))
            put(CalendarContract.Events.DTSTART, parseIso8601(args.getString("start_time")))
            put(CalendarContract.Events.DTEND, parseIso8601(args.getString("end_time")))
            put(CalendarContract.Events.DESCRIPTION, args.optString("description", ""))
            put(CalendarContract.Events.CALENDAR_ID, 1)  // Primary calendar
            put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id)
        }

        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
        if (uri != null) "Event created: $uri" else "Failed to create event"
    }

    private fun parseIso8601(s: String): Long {
        return java.time.Instant.parse(s).toEpochMilli()
    }

    // --- SMS ---
    private suspend fun sendSms(phone: String, message: String): String = withContext(Dispatchers.IO) {
        try {
            SmsManager.getDefault().sendTextMessage(phone, null, message, null, null)
            "SMS sent to $phone"
        } catch (e: Exception) {
            "Failed to send SMS: ${e.message}"
        }
    }

    data class Function(
        val name: String,
        val description: String,
        val parameters: String,  // JSON Schema
        val handler: (JSONObject) -> String
    )

    fun shutdown() {
        scope.cancel()
    }
}