package org.kaijinlab.tap_ducky

import java.util.Locale

/**
 * Validated ATTACKMODE operands. The runtime keeps the same shape as the
 * reference runner: every command starts from the payload's baseline identity,
 * omitted fields fall back to it, and OFF wins if both HID and OFF appear.
 */
internal data class AttackModeSpec(
  val wantHid: Boolean = false,
  val wantOff: Boolean = false,
  val vid: Int? = null,
  val pid: Int? = null,
  val vidRandom: Boolean = false,
  val pidRandom: Boolean = false,
  val vidVariable: String? = null,
  val pidVariable: String? = null,
  val manufacturer: String? = null,
  val product: String? = null,
  val serial: String? = null,
  val manufacturerRandom: Boolean = false,
  val productRandom: Boolean = false,
  val serialRandom: Boolean = false,
  val unsupportedComposite: Boolean = false,
)

/**
 * Parse and validate `ATTACKMODE` tokens with DuckyScript 3.0 semantics.
 *
 * Composite modes a phone cannot provide (STORAGE, SERIAL, RNDIS*, ECM) are
 * accepted and flagged so the runtime can warn and keep HID. Unknown tokens
 * are hard errors, matching the reference runner.
 */
internal fun parseAttackModeSpec(tokens: List<String>, lineNumber: Int): AttackModeSpec {
  var spec = AttackModeSpec()
  fun fail(message: String): Nothing =
    throw IllegalArgumentException("Line $lineNumber: $message")

  for (raw in tokens) {
    val token = raw.uppercase(Locale.US)
    when {
      token == "HID" -> spec = spec.copy(wantHid = true)
      token == "OFF" -> spec = spec.copy(wantOff = true)

      token.startsWith("VID_") -> {
        val value = raw.substring(4)
        spec = when {
          value.equals("RANDOM", ignoreCase = true) ->
            spec.copy(vid = null, vidVariable = null, vidRandom = true)
          value.startsWith('$') -> {
            if (value.length == 1) fail("ATTACKMODE VID_ requires a value")
            spec.copy(vid = null, vidVariable = value, vidRandom = false)
          }
          else -> spec.copy(
            vid = parseAttackModeHex(value) ?: fail("invalid ATTACKMODE VID '$value'"),
            vidVariable = null,
            vidRandom = false,
          )
        }
      }

      token.startsWith("PID_") -> {
        val value = raw.substring(4)
        spec = when {
          value.equals("RANDOM", ignoreCase = true) ->
            spec.copy(pid = null, pidVariable = null, pidRandom = true)
          value.startsWith('$') -> {
            if (value.length == 1) fail("ATTACKMODE PID_ requires a value")
            spec.copy(pid = null, pidVariable = value, pidRandom = false)
          }
          else -> spec.copy(
            pid = parseAttackModeHex(value) ?: fail("invalid ATTACKMODE PID '$value'"),
            pidVariable = null,
            pidRandom = false,
          )
        }
      }

      token.startsWith("MAN_") -> {
        val value = raw.substring(4)
        spec = if (value.equals("RANDOM", ignoreCase = true)) {
          spec.copy(manufacturer = null, manufacturerRandom = true)
        } else {
          spec.copy(manufacturer = value, manufacturerRandom = false)
        }
      }

      token.startsWith("PROD_") -> {
        val value = raw.substring(5)
        spec = if (value.equals("RANDOM", ignoreCase = true)) {
          spec.copy(product = null, productRandom = true)
        } else {
          spec.copy(product = value, productRandom = false)
        }
      }

      token.startsWith("SERIAL_") -> {
        val value = raw.substring(7)
        spec = if (value.equals("RANDOM", ignoreCase = true)) {
          spec.copy(serial = null, serialRandom = true)
        } else {
          spec.copy(serial = value, serialRandom = false)
        }
      }

      token == "STORAGE" || token == "SERIAL" || token == "RNDIS" ||
        token.startsWith("RNDIS_") || token == "ECM_ETHERNET" ->
        spec = spec.copy(unsupportedComposite = true)

      else -> fail("unsupported ATTACKMODE token '$raw'")
    }
  }
  return spec
}

private fun parseAttackModeHex(value: String): Int? {
  var text = value
  if (text.length >= 2 && text[0] == '0' && (text[1] == 'x' || text[1] == 'X')) {
    text = text.substring(2)
  }
  if (text.isEmpty() || text.length > 4) return null
  if (!text.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
  return text.toInt(16)
}

/**
 * Build the USB detach/reconnect script used by ATTACKMODE.
 *
 * soft_connect pulls the data lines up or down without unbinding the gadget.
 * That matters on phones whose vendor USB state machine rebinds the UDC a
 * moment after an explicit unbind (observed as -EBUSY on the Honor LDY-AN00);
 * the gadget stays bound and the host sees a clean disconnect. Controllers
 * without soft_connect fall back to the configfs UDC attribute, where an
 * already-bound gadget counts as a successful bind.
 */
internal fun buildAttackModeUsbScript(
  detached: Boolean,
  gadgetDir: String,
  udcHint: String,
): String {
  val verb = if (detached) "disconnect" else "connect"
  val fallback = if (detached) {
    "echo '' > \"\$G/UDC\""
  } else {
    """
    V=${'$'}(cat "${'$'}G/UDC" 2>/dev/null || true)
    if [ -n "${'$'}V" ]; then
      echo "already_bound:${'$'}V"
      exit 0
    fi
    [ -n '$udcHint' ] || exit 1
    printf '%s' '$udcHint' > "${'$'}G/UDC"
    echo "udc_bind:$udcHint"
    """.trimIndent()
  }
  return """
    set -e
    B=""
    for base in /config/usb_gadget /sys/kernel/config/usb_gadget; do
      if [ -d "${'$'}base" ]; then B="${'$'}base"; break; fi
    done
    [ -n "${'$'}B" ]
    G="${'$'}B/$gadgetDir"
    U=${'$'}(cat "${'$'}G/UDC" 2>/dev/null || true)
    [ -n "${'$'}U" ] || U='$udcHint'
    if [ -n "${'$'}U" ] && [ -e "/sys/class/udc/${'$'}U/soft_connect" ] &&
      printf $verb > "/sys/class/udc/${'$'}U/soft_connect" 2>/dev/null; then
      echo "soft_connect:$verb:${'$'}U"
      exit 0
    fi
    $fallback
  """.trimIndent()
}
