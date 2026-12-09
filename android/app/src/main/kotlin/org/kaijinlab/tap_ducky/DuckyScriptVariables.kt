package org.kaijinlab.tap_ducky

import java.util.concurrent.CountDownLatch
import kotlin.random.Random

internal open class DuckyScriptValueException(message: String) : IllegalArgumentException(message)
internal class DuckyVariableException(message: String) : DuckyScriptValueException(message)

internal class DuckyButtonPrompt(
  private val executionId: String,
  val id: String,
  private val availableAtMs: Long,
  val cooldownMs: Long = 0,
) {
  private val completed = CountDownLatch(1)
  @Volatile
  var confirmedAtMs: Long? = null
    private set

  fun confirm(executionId: String, promptId: String, nowMs: Long): Boolean {
    if (this.executionId != executionId || id != promptId ||
      completed.count == 0L || nowMs < availableAtMs
    ) return false
    confirmedAtMs = nowMs
    completed.countDown()
    return true
  }

  fun cancel() = completed.countDown()

  fun awaitConfirmation(): Long? {
    completed.await()
    return confirmedAtMs
  }
}

internal class DuckyScriptVariables(
  private val readUsb: (String) -> Int?,
  private val strokeFor: (Char) -> KeyStroke?,
  private val seed: Int = Random.Default.nextInt(65536),
  private val setConfigCount: (Int) -> Unit = {},
  private val setExfilReflection: (Boolean) -> Boolean = { true },
) {
  private var randomSeed = seed and 0xFFFF
  private var random = Random(randomSeed)
  private var randomMin = 0
  private var randomMax = 9
  private var buttonPressed = false
  private var buttonEnabled = true
  private var buttonInputClosed = false
  private var injectingLedsEnabled = true
  private var systemLedsEnabled = true
  private var buttonDefined = false
  private var buttonCallbackEnabled = false
  private var buttonCallbackPending = false
  private var buttonCallbackRunning = false
  private var buttonTimeoutMs = 1000
  private var lastButtonPressMs: Long? = null
  private var parseSpeedMs = 0
  private var osOverride: Int? = null
  private var jitterEnabled = false
  private var jitterMaxMs = 20
  private var storageActivityTimeout = 1000
  private var storageLedsEnabled = true
  private var ledContinuousStorageActivity = true
  private var exfilLedsEnabled = true
  private var ledShowCaps = true
  private var ledShowNum = true
  private var ledShowScroll = true
  private var exfilModeEnabled = false

  @Synchronized fun recordButtonPress(elapsedMs: Long) {
    lastButtonPressMs = elapsedMs
    buttonPressed = true
  }

  @Synchronized fun buttonCooldownRemainingMs(nowMs: Long): Long = lastButtonPressMs?.let { pressedAt ->
    (pressedAt + buttonTimeoutMs - nowMs).coerceAtLeast(0L)
  } ?: 0L

  @Synchronized fun tryRecordButtonPress(elapsedMs: Long): Boolean {
    if (!canPressScriptButton() || buttonCallbackPending || buttonCooldownRemainingMs(elapsedMs) > 0) return false
    recordButtonPress(elapsedMs)
    if (buttonCallbackEnabled) buttonCallbackPending = true
    return true
  }

  @Synchronized fun defineButtonCallback() {
    buttonDefined = true
    buttonCallbackEnabled = true
    buttonCallbackPending = false
  }

  @Synchronized fun beginPendingButtonCallback(): Boolean {
    if (!buttonCallbackPending || buttonCallbackRunning) return false
    buttonCallbackPending = false
    buttonCallbackRunning = true
    return true
  }

  @Synchronized fun finishButtonCallback() {
    buttonCallbackRunning = false
  }

  @Synchronized fun canPressScriptButton(): Boolean = buttonEnabled && !buttonCallbackRunning && !buttonInputClosed

  @Synchronized fun closeScriptButtonInput() {
    buttonInputClosed = true
  }

  /** Runtime-state reset used by RESTART_PAYLOAD. */
  @Synchronized fun resetForRestart() {
    buttonPressed = false
    buttonEnabled = true
    buttonInputClosed = false
    buttonDefined = false
    buttonCallbackEnabled = false
    buttonCallbackPending = false
    buttonCallbackRunning = false
    buttonTimeoutMs = 1000
    lastButtonPressMs = null
    injectingLedsEnabled = true
    systemLedsEnabled = true
    osOverride = null
    jitterEnabled = false
    jitterMaxMs = 20
    storageActivityTimeout = 1000
    storageLedsEnabled = true
    ledContinuousStorageActivity = true
    exfilLedsEnabled = true
    ledShowCaps = true
    ledShowNum = true
    ledShowScroll = true
    if (exfilModeEnabled) setExfilReflection(false)
    exfilModeEnabled = false
  }

  /** Inactivity threshold used by WAIT_FOR_STORAGE_INACTIVITY. */
  @Synchronized fun storageActivityTimeoutMs(): Int = storageActivityTimeout

  /** Whether payload jitter currently perturbs keystroke pacing. */
  @Synchronized fun jitterActive(): Boolean = jitterEnabled

  /**
   * Inter-keystroke delay. Jitter picks a random value from 0 to
   * $_JITTER_MAX and never shortens an explicit per-character delay.
   */
  @Synchronized fun interKeyDelayMs(baseMs: Int): Int {
    val base = baseMs.coerceAtLeast(0)
    if (!jitterEnabled) return base
    return maxOf(base, random.nextInt(0, jitterMaxMs + 1))
  }

  @Synchronized fun read(name: String): Int? = when (name) {
    BUTTON_ENABLED -> if (buttonEnabled) 1 else 0
    BUTTON_USER_DEFINED -> if (buttonCallbackEnabled) 1 else 0
    INJECTING_LEDS_ENABLED -> if (injectingLedsEnabled) 1 else 0
    SYSTEM_LEDS_ENABLED -> if (systemLedsEnabled) 1 else 0
    BUTTON_PUSH_RECEIVED -> if (buttonPressed) 1 else 0
    "\$_BUTTON_TIMEOUT" -> buttonTimeoutMs
    "\$_PAYLOAD_PARSE_SPEED" -> parseSpeedMs
    DuckyScriptHostOs.variable -> osOverride ?: readUsb(name)
      ?: throw DuckyVariableException("$name is unavailable for the current USB gadget")
    DuckyScriptHostOs.hostVariable -> readUsb(DuckyScriptHostOs.variable)
      ?: throw DuckyVariableException("$name is unavailable for the current USB gadget")
    "\$_JITTER_ENABLED" -> if (jitterEnabled) 1 else 0
    "\$_JITTER_MAX" -> jitterMaxMs
    "\$_STORAGE_ACTIVITY_TIMEOUT" -> storageActivityTimeout
    "\$_STORAGE_LEDS_ENABLED" -> if (storageLedsEnabled) 1 else 0
    "\$_LED_CONTINUOUS_SHOW_STORAGE_ACTIVITY", "\$_LED_SHOW_STORAGE_ACTIVITY" ->
      if (ledContinuousStorageActivity) 1 else 0
    "\$_EXFIL_LEDS_ENABLED" -> if (exfilLedsEnabled) 1 else 0
    "\$_LED_SHOW_CAPS" -> if (ledShowCaps) 1 else 0
    "\$_LED_SHOW_NUM" -> if (ledShowNum) 1 else 0
    "\$_LED_SHOW_SCROLL" -> if (ledShowScroll) 1 else 0
    "\$_EXFIL_MODE_ENABLED" -> if (exfilModeEnabled) 1 else 0
    "\$_RANDOM_MIN" -> randomMin
    "\$_RANDOM_MAX" -> randomMax
    "\$_RANDOM_SEED" -> randomSeed
    "\$_RANDOM_INT" -> {
      if (randomMin > randomMax) throw DuckyVariableException("\$_RANDOM_MIN exceeds \$_RANDOM_MAX")
      random.nextInt(randomMin, randomMax + 1)
    }
    "\$_RANDOM_UINT16" -> random.nextInt(65536)
    in randomAsciiSets -> randomAsciiSets.getValue(name).random(random).code
    in randomKeySets -> {
      val keys = randomKeySets.getValue(name).mapNotNull(strokeFor)
        .filter { it.terminatorKeyCode == null }
      if (keys.isEmpty()) throw DuckyVariableException("No single-stroke characters for $name in the selected layout")
      val stroke = keys.random(random)
      (stroke.modifiers shl 8) or stroke.keyCode
    }
    in usbVariables -> readUsb(name)
      ?: throw DuckyVariableException("$name is unavailable for the current USB gadget")
    in unavailable -> throw DuckyVariableException("$name is a Hak5 variable unavailable in TapDucky")
    else -> null
  }

  @Synchronized fun write(name: String, value: Int): Boolean {
    when (name) {
      INJECTING_LEDS_ENABLED -> injectingLedsEnabled = value != 0
      SYSTEM_LEDS_ENABLED -> systemLedsEnabled = value != 0
      BUTTON_ENABLED -> {
        buttonEnabled = value != 0
        if (!buttonEnabled) buttonCallbackPending = false
      }
      BUTTON_USER_DEFINED -> {
        if (value != 0 && !buttonDefined) {
          throw DuckyVariableException("\$_BUTTON_USER_DEFINED requires a BUTTON_DEF")
        }
        buttonCallbackEnabled = value != 0
        if (!buttonCallbackEnabled) buttonCallbackPending = false
      }
      BUTTON_PUSH_RECEIVED -> buttonPressed = value != 0
      DuckyScriptHostOs.variable -> {
        if (value !in 0..65535) {
          throw DuckyVariableException("$name requires a value from 0 to 65535, got $value")
        }
        osOverride = value
      }
      "\$_HOST_CONFIGURATION_REQUEST_COUNT" -> {
        if (value !in 0..65535) {
          throw DuckyVariableException("$name requires a value from 0 to 65535, got $value")
        }
        setConfigCount(value)
      }
      "\$_JITTER_ENABLED" -> jitterEnabled = value != 0
      "\$_JITTER_MAX" -> {
        if (value !in 0..65535) {
          throw DuckyVariableException("$name requires a value from 0 to 65535, got $value")
        }
        jitterMaxMs = value
      }
      "\$_STORAGE_ACTIVITY_TIMEOUT" -> {
        if (value !in 0..65535) {
          throw DuckyVariableException("$name requires a value from 0 to 65535, got $value")
        }
        storageActivityTimeout = value
      }
      "\$_STORAGE_LEDS_ENABLED" -> storageLedsEnabled = value != 0
      "\$_LED_CONTINUOUS_SHOW_STORAGE_ACTIVITY", "\$_LED_SHOW_STORAGE_ACTIVITY" ->
        ledContinuousStorageActivity = value != 0
      "\$_EXFIL_LEDS_ENABLED" -> exfilLedsEnabled = value != 0
      "\$_LED_SHOW_CAPS" -> ledShowCaps = value != 0
      "\$_LED_SHOW_NUM" -> ledShowNum = value != 0
      "\$_LED_SHOW_SCROLL" -> ledShowScroll = value != 0
      "\$_EXFIL_MODE_ENABLED" -> {
        val enabled = value != 0
        if (enabled != exfilModeEnabled && setExfilReflection(enabled)) {
          exfilModeEnabled = enabled
        }
      }
      "\$_RANDOM_SEED" -> {
        if (value !in 0..65535) {
          throw DuckyVariableException("$name requires a value from 0 to 65535, got $value")
        }
        randomSeed = value
        random = Random(randomSeed)
      }
      "\$_BUTTON_TIMEOUT", "\$_RANDOM_MIN", "\$_RANDOM_MAX", "\$_PAYLOAD_PARSE_SPEED" -> {
        if (value !in 0..65535) {
          throw DuckyVariableException("$name requires a value from 0 to 65535, got $value")
        }
        when (name) {
          "\$_BUTTON_TIMEOUT" -> buttonTimeoutMs = value
          "\$_PAYLOAD_PARSE_SPEED" -> parseSpeedMs = value
          "\$_RANDOM_MIN" -> randomMin = value
          else -> randomMax = value
        }
      }
      in readOnly -> throw DuckyVariableException("$name is read-only")
      in unavailable -> throw DuckyVariableException("$name is a Hak5 variable unavailable in TapDucky")
      else -> return false
    }
    return true
  }

  companion object {
    const val BUTTON_ENABLED = "\$_BUTTON_ENABLED"
    const val BUTTON_PUSH_RECEIVED = "\$_BUTTON_PUSH_RECEIVED"
    const val BUTTON_USER_DEFINED = "\$_BUTTON_USER_DEFINED"
    const val INJECTING_LEDS_ENABLED = "\$_INJECTING_LEDS_ENABLED"
    const val SYSTEM_LEDS_ENABLED = "\$_SYSTEM_LEDS_ENABLED"
    private const val lower = "abcdefghijklmnopqrstuvwxyz"
    private const val upper = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val digits = "0123456789"
    private const val special = "!@#\$%^&*()"
    private val randomAsciiSets = mapOf(
      "\$_RANDOM_ASCII_LOWER_LETTER" to lower,
      "\$_RANDOM_ASCII_UPPER_LETTER" to upper,
      "\$_RANDOM_ASCII_LETTER" to lower + upper,
      "\$_RANDOM_ASCII_NUMBER" to digits,
      "\$_RANDOM_ASCII_SPECIAL" to special,
      "\$_RANDOM_ASCII_CHAR" to lower + upper + digits + special,
    )
    private val randomKeySets = mapOf(
      "\$_RANDOM_LOWER_LETTER_KEYCODE" to lower,
      "\$_RANDOM_UPPER_LETTER_KEYCODE" to upper,
      "\$_RANDOM_LETTER_KEYCODE" to lower + upper,
      "\$_RANDOM_NUMBER_KEYCODE" to digits,
      "\$_RANDOM_SPECIAL_KEYCODE" to special,
      "\$_RANDOM_CHAR_KEYCODE" to lower + upper + digits + special,
    )
    private val usbVariables = setOf(
      DuckyScriptHostOs.variable, DuckyScriptHostOs.hostVariable,
      "\$_CURRENT_VID", "\$_CURRENT_PID", "\$_CURRENT_ATTACKMODE",
      "\$_STORAGE_ACTIVE",
      "\$_CAPSLOCK_ON", "\$_NUMLOCK_ON", "\$_SCROLLLOCK_ON",
      "\$_SAVED_CAPSLOCK_ON", "\$_SAVED_NUMLOCK_ON", "\$_SAVED_SCROLLLOCK_ON",
      "\$_RECEIVED_HOST_LOCK_LED_REPLY", "\$_HOST_CONFIGURATION_REQUEST_COUNT",
    )
    val writableUsbVariables = setOf(
      DuckyScriptHostOs.variable, "\$_HOST_CONFIGURATION_REQUEST_COUNT",
    )
    val readOnly = (usbVariables - writableUsbVariables) + randomKeySets.keys + randomAsciiSets.keys +
      setOf("\$_RANDOM_INT", "\$_RANDOM_UINT16")
    val unavailable = emptySet<String>()
    val reserved = readOnly + unavailable + setOf(
      BUTTON_ENABLED, BUTTON_USER_DEFINED, BUTTON_PUSH_RECEIVED, "\$_BUTTON_TIMEOUT",
      "\$_RANDOM_MIN", "\$_RANDOM_MAX", "\$_RANDOM_SEED",
      INJECTING_LEDS_ENABLED, SYSTEM_LEDS_ENABLED,
      "\$_PAYLOAD_PARSE_SPEED", DuckyScriptHostOs.variable, DuckyScriptHostOs.hostVariable,
      "\$_HOST_CONFIGURATION_REQUEST_COUNT",
      "\$_JITTER_ENABLED", "\$_JITTER_MAX",
      "\$_STORAGE_ACTIVITY_TIMEOUT", "\$_STORAGE_LEDS_ENABLED",
      "\$_LED_CONTINUOUS_SHOW_STORAGE_ACTIVITY", "\$_EXFIL_LEDS_ENABLED",
      "\$_LED_SHOW_CAPS", "\$_LED_SHOW_NUM", "\$_LED_SHOW_SCROLL",
      "\$_LED_SHOW_STORAGE_ACTIVITY", "\$_EXFIL_MODE_ENABLED",
    )
  }
}

internal fun hak5UsbId(descriptor: String?): Int? {
  val hex = descriptor?.trim() ?: return null
  val digits = if (hex.startsWith("0x", ignoreCase = true)) hex.drop(2) else hex
  val id = digits.toIntOrNull(16)?.takeIf { it in 0..65535 } ?: return null
  return ((id and 0xff) shl 8) or (id shr 8)
}

internal fun decodeDuckyKeyStroke(value: Int): KeyStroke {
  val keyCode = value and 0xff
  if (value !in 4..65535 || keyCode !in 4..0xdf) {
    throw DuckyVariableException("INJECT_VAR requires a valid keyboard scancode")
  }
  return KeyStroke(modifiers = value shr 8, keyCode = keyCode)
}
