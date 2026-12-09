package org.kaijinlab.tap_ducky

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Watches notifications for a trigger such as "TD <payload name>" and runs the
 * matching payload through the existing background script service. The
 * listener only receives notifications after the user grants TapDucky
 * notification access in system settings.
 */
class NotificationTriggerService : NotificationListenerService() {
  private val executor = Executors.newSingleThreadExecutor()
  private val dedupLock = Any()
  private var lastKey: String? = null
  private var lastAt = 0L

  override fun onListenerConnected() {
    super.onListenerConnected()
    log("Listener connected")
  }

  override fun onNotificationPosted(sbn: StatusBarNotification?) {
    val notification = sbn ?: return
    if (notification.packageName == packageName) return
    if (notification.isOngoing) return
    if ((notification.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
    val text = notificationText(notification.notification)
    if (text.isBlank()) return
    log("Notification from ${notification.packageName}: ${text.take(120)}")
    executor.execute {
      try {
        handle(notification, text)
      } catch (t: Throwable) {
        log("Notification trigger failed: ${t.message ?: t}")
      }
    }
  }

  private fun handle(sbn: StatusBarNotification, text: String) {
    val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val settings = readObject(prefs.getString(SETTINGS_KEY, null)) ?: return
    if (!settings.optBoolean("notificationTriggerEnabled", false)) return
    val usbCode = settings.optString("notificationTriggerUsbCode", "TDEU").trim()
    val bleCode = settings.optString("notificationTriggerBleCode", "TDEB").trim()
    if (usbCode.isEmpty() && bleCode.isEmpty()) return
    val payloads = readPayloads(prefs)
    if (payloads.isEmpty()) return

    val usbMatch = if (usbCode.isEmpty()) {
      null
    } else {
      NotificationTriggerMatcher.find(text, usbCode, payloads)
    }
    val bleMatch = if (bleCode.isEmpty()) {
      null
    } else {
      NotificationTriggerMatcher.find(text, bleCode, payloads)
    }
    val transport: String
    val match: NotificationTriggerMatcher.Match
    when {
      usbMatch != null && (bleMatch == null || usbMatch.codeStart <= bleMatch.codeStart) -> {
        match = usbMatch
        transport = TRANSPORT_USB
      }
      bleMatch != null -> {
        match = bleMatch
        transport = TRANSPORT_BLE
      }
      else -> return
    }
    val payload = match.payload
    if (payload.hasMissingRequiredParameter) {
      log("Ignored ${payload.name}: required parameters have no defaults")
      return
    }

    val now = SystemClock.elapsedRealtime()
    val key = "${sbn.key}|$transport|${payload.name}"
    synchronized(dedupLock) {
      if (key == lastKey && now - lastAt < DEDUP_MS) return
      lastKey = key
      lastAt = now
    }

    val delayMultiplier = settings.optDouble("delayMultiplier", 1.0)
      .takeIf { it.isFinite() && it > 0 } ?: 1.0
    val label = if (transport == TRANSPORT_BLE) "Bluetooth" else "USB"
    val intent = Intent(this, GadgetForegroundService::class.java).apply {
      action = GadgetForegroundService.ACTION_EXECUTE_SCRIPT
      putExtra(GadgetForegroundService.EXTRA_SCRIPT, payload.script)
      putExtra(GadgetForegroundService.EXTRA_DELAY_MULTIPLIER, delayMultiplier)
      putExtra(GadgetForegroundService.EXTRA_PROFILE_TYPE, transport)
      putExtra(GadgetForegroundService.EXTRA_TITLE, "Notification trigger: ${payload.name} ($label)")
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      startForegroundService(intent)
    } else {
      startService(intent)
    }
    log("Triggered ${payload.name} via $label from ${sbn.packageName}")
  }

  private fun notificationText(notification: Notification): String {
    val extras = notification.extras
    val parts = ArrayList<CharSequence?>()
    parts.add(extras.getCharSequence(Notification.EXTRA_TITLE))
    parts.add(extras.getCharSequence(Notification.EXTRA_TEXT))
    parts.add(extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
    parts.add(extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
    parts.add(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE))
    extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { parts.add(it) }
    return parts.filterNotNull().joinToString("\n") { it.toString() }
  }

  private fun readPayloads(prefs: android.content.SharedPreferences): List<NotificationTriggerMatcher.TriggerPayload> {
    val raw = prefs.getString(PAYLOADS_KEY, null) ?: return emptyList()
    val array = try {
      JSONArray(raw)
    } catch (_: Throwable) {
      return emptyList()
    }
    val out = ArrayList<NotificationTriggerMatcher.TriggerPayload>()
    for (i in 0 until array.length()) {
      val obj = array.optJSONObject(i) ?: continue
      val name = obj.optString("name").trim()
      val script = obj.optString("script")
      if (name.isEmpty() || script.isBlank()) continue
      var missingRequiredParameter = false
      val parameters = obj.optJSONArray("parameters")
      if (parameters != null) {
        for (j in 0 until parameters.length()) {
          val parameter = parameters.optJSONObject(j) ?: continue
          if (parameter.optBoolean("required", false) &&
            parameter.optString("defaultValue").trim().isEmpty()
          ) {
            missingRequiredParameter = true
            break
          }
        }
      }
      out.add(
        NotificationTriggerMatcher.TriggerPayload(
          name = name,
          script = script,
          hasMissingRequiredParameter = missingRequiredParameter,
        ),
      )
    }
    return out
  }

  private fun readObject(raw: String?): JSONObject? {
    if (raw.isNullOrBlank()) return null
    return try {
      JSONObject(raw)
    } catch (_: Throwable) {
      null
    }
  }

  private fun log(message: String) {
    android.util.Log.i("TapDuckyTrigger", message)
    try {
      BackendProvider.get(applicationContext).logBus.log("trigger", message)
    } catch (_: Throwable) {
    }
  }

  companion object {
    private const val SETTINGS_KEY = "flutter.tapducky.settings.v1"
    private const val PAYLOADS_KEY = "flutter.tapducky.payloads.v1"
    private const val PREFS = "FlutterSharedPreferences"
    private const val DEDUP_MS = 10_000L
    private const val TRANSPORT_USB = "usb"
    private const val TRANSPORT_BLE = "ble"
  }
}
