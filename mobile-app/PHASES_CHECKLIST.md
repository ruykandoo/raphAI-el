# raphAI-el Mobile Secretary — Phase Checklist

**Device:** Realme 16 Pro 5G (Dimensity 7300 Max, 12GB+14GB RAM, 7000mAh)  
**OS:** ColorOS 17 / Android (API 35 target)  
**Carrier:** Jio (India, Andhra Pradesh)  
**Scope:** Phase 1 = mobile app only (no VPS, no home server). Live voice answering deferred.

---

## Phase 0: Android App Foundation
- [x] Project structure created (Kotlin + AndroidX)
- [x] AndroidManifest.xml with all permissions (CALENDAR, SMS, PHONE_STATE, NOTIFICATIONS, BOOT_COMPLETED, FOREGROUND_SERVICE)
- [x] Gradle dependencies configured (WorkManager, Lifecycle, Preference, Material)
- [x] Gradle sync fix: removed duplicate repositories from project build.gradle.kts
    (settings.gradle.kts already declares them via dependencyResolutionManagement)
- [x] MainActivity home screen (busy status, open calendar, set busy mode)
- [x] BusyModeActivity UI (toggle, reason, end time, save)
- [x] Runtime permission requests on first launch

## Phase 1: Google Calendar Sync (via CalendarContract — no OAuth setup)
- [x] CalendarHelper.kt: read upcoming events from local calendar DB (synced from Google)
- [x] CalendarHelper.kt: insert callback events (syncs up to Google Calendar cloud)
- [x] Query helper for events in next N minutes
- [x] Integrated CalendarViewActivity: view upcoming events inside app (no external app needed)
- [ ] User must add Google account to phone and enable Calendar sync (manual step)
- [ ] Test: create event on phone, verify it appears in integrated calendar view

## Phase 2: 15-Minute Reminders
- [x] ReminderWorker.kt (WorkManager, periodic every 15 min)
- [x] Local notification: "Event in 15 minutes: <title> at <time>"
- [x] BootReceiver.kt: re-schedule reminders after reboot
- [x] Works when app is closed
- [ ] Test: create event starting in 20 min, verify notification fires at 15 min

## Phase 3: Busy / Meeting / Movie Mode
- [x] BusyModeActivity: toggle on/off
- [x] Reason options: Meeting, Movie, Other (custom text)
- [x] End date + time picker (DatePickerDialog + TimePickerDialog)
- [x] Persisted in DataStore
- [x] CallMonitorService foreground service starts/stops with toggle
- [x] PhoneStateListener detects incoming call during busy mode
- [x] Missed call detected (RINGING → IDLE without answer)
- [x] Auto SMS sent: "I'm in <reason> until <end>. Call me back after <end> or leave a message."
- [ ] Test: enable busy mode, call from another phone, verify SMS is sent

## Phase 4: Callback Booking (from caller SMS reply)
- [ ] Parse incoming SMS from caller for a time (e.g., "call me at 4pm")
- [ ] Save callback to Google Calendar via CalendarHelper
- [ ] Send confirmation SMS to caller

## Phase 5: Build & Install on Realme 16 Pro
- [ ] Generate APK (Android Studio: Build > Build Bundle(s) / APK(s))
- [ ] Transfer APK to phone (USB / Bluetooth / ADB)
- [ ] Install APK (enable "Install from unknown sources" if needed)
- [ ] Grant all permissions manually: Calendar, SMS, Phone, Notifications
- [ ] Disable battery optimization for the app (Settings > Apps > raphAI-el Secretary > Battery > Unrestricted)
- [ ] End-to-end test: busy mode → missed call → SMS reply → reminder notification

---

## Current Status
**Phase 0 complete.** Source code written. Next: build APK and install on your Realme.

## Notes
- Calendar reads/writes use Android's built-in CalendarContract, so it works with your existing Google Calendar account on the phone — no Google Cloud Console or OAuth credentials needed.
- SMS replies go out from your Jio SIM; standard SMS charges apply.
- No VPS or home server is involved in Phase 1.
