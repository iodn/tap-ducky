package org.kaijinlab.tap_ducky

import java.util.Locale

/**
 * Matches a trigger such as "TD My Payload" in notification text. The code is
 * matched case-insensitively at a word boundary, must be followed by a
 * separator, and the remainder must start with a known payload name. Longer
 * payload names win so "Test payload" is preferred over "Test".
 */
internal object NotificationTriggerMatcher {
  data class TriggerPayload(
    val name: String,
    val script: String,
    val hasMissingRequiredParameter: Boolean = false,
  )

  data class Match(
    val payload: TriggerPayload,
    val codeStart: Int,
  )

  fun find(text: String, code: String, payloads: List<TriggerPayload>): Match? {
    val trigger = code.trim()
    if (text.isBlank() || trigger.isEmpty()) return null
    val candidates = payloads
      .filter { it.name.isNotBlank() && it.script.isNotBlank() }
      .sortedByDescending { it.name.length }
    if (candidates.isEmpty()) return null

    val lowerText = text.lowercase(Locale.US)
    val lowerCode = trigger.lowercase(Locale.US)
    var from = 0
    while (true) {
      val index = lowerText.indexOf(lowerCode, from)
      if (index < 0) return null
      from = index + lowerCode.length
      if (index > 0 && text[index - 1].isLetterOrDigit()) continue

      val restRaw = text.substring(index + trigger.length)
      val separator = restRaw.firstOrNull() ?: continue
      if (!separator.isWhitespace() && separator != ':' && separator != '-') continue
      val rest = restRaw.trimStart { it.isWhitespace() || it == ':' || it == '-' }
      for (payload in candidates) {
        val name = payload.name
        if (rest.length < name.length) continue
        if (!rest.regionMatches(0, name, 0, name.length, ignoreCase = true)) continue
        if (rest.length == name.length || !rest[name.length].isLetterOrDigit()) {
          return Match(payload, index)
        }
      }
    }
  }
}
