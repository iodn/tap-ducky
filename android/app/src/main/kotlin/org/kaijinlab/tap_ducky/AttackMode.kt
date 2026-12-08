package org.kaijinlab.tap_ducky

import java.util.Locale
import kotlin.random.Random
import org.json.JSONObject

/**
 * Validated ATTACKMODE operands. The runtime keeps the same shape as the
 * reference runner: every command starts from the payload's baseline identity,
 * omitted fields fall back to it, and OFF wins if both HID and OFF appear.
 */
internal data class AttackModeSpec(
  val wantHid: Boolean = false,
  val wantOff: Boolean = false,
  val wantStorage: Boolean = false,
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
      token == "STORAGE" -> spec = spec.copy(wantStorage = true)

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

      token == "SERIAL" || token == "RNDIS" ||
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

/** USB identity applied by an ATTACKMODE command. */
data class AttackModeIdentity(
  val vid: Int,
  val pid: Int,
  val manufacturer: String,
  val product: String,
  val serial: String,
)

/** Serialize the session baseline so a new process can undo a spoof. */
internal fun AttackModeIdentity.toJsonString(): String = JSONObject()
  .put("vid", vid)
  .put("pid", pid)
  .put("manufacturer", manufacturer)
  .put("product", product)
  .put("serial", serial)
  .toString()

internal fun parseAttackModeIdentityJson(raw: String?): AttackModeIdentity? {
  if (raw.isNullOrBlank()) return null
  return try {
    val json = JSONObject(raw)
    AttackModeIdentity(
      vid = json.getInt("vid"),
      pid = json.getInt("pid"),
      manufacturer = json.getString("manufacturer"),
      product = json.getString("product"),
      serial = json.getString("serial"),
    )
  } catch (_: Exception) {
    null
  }
}

/**
 * Resolve one ATTACKMODE identity against the session baseline.
 *
 * Every command starts from the baseline identity, omitted fields fall back to
 * it, and an explicit zero VID/PID keeps the baseline value, matching the
 * reference runner. Variables are numeric in this engine; out-of-range or
 * undefined variables are hard errors.
 */
internal fun resolveAttackModeIdentity(
  spec: AttackModeSpec,
  baseline: AttackModeIdentity,
  lineNumber: Int,
  readVariable: (String) -> Int?,
  random: Random = Random.Default,
): AttackModeIdentity {
  fun fail(message: String): Nothing =
    throw IllegalArgumentException("Line $lineNumber: $message")

  fun resolveWord(kind: String, literal: Int?, variable: String?, isRandom: Boolean, base: Int): Int {
    val value = when {
      isRandom -> random.nextInt(1, 0xFFFF)
      literal != null -> literal
      variable != null -> {
        val resolved = readVariable(variable)
          ?: fail("ATTACKMODE $kind variable $variable is not defined")
        if (resolved < 0 || resolved > 0xFFFF) {
          fail("ATTACKMODE $kind value $resolved is out of range")
        }
        resolved
      }
      else -> base
    }
    return if (value == 0) base else value
  }

  fun resolveText(
    literal: String?,
    isRandom: Boolean,
    length: Int,
    digitsOnly: Boolean,
    base: String,
  ): String = when {
    isRandom -> if (digitsOnly) randomDigits(random, length) else randomAlphanumeric(random, length)
    literal != null -> literal
    else -> base
  }

  return AttackModeIdentity(
    vid = resolveWord("VID_", spec.vid, spec.vidVariable, spec.vidRandom, baseline.vid),
    pid = resolveWord("PID_", spec.pid, spec.pidVariable, spec.pidRandom, baseline.pid),
    manufacturer = resolveText(spec.manufacturer, spec.manufacturerRandom, 12, false, baseline.manufacturer),
    product = resolveText(spec.product, spec.productRandom, 12, false, baseline.product),
    serial = resolveText(spec.serial, spec.serialRandom, 12, true, baseline.serial),
  )
}

private const val RANDOM_ALPHANUMERIC = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

private fun randomAlphanumeric(random: Random, length: Int): String =
  buildString(length) {
    repeat(length) { append(RANDOM_ALPHANUMERIC[random.nextInt(RANDOM_ALPHANUMERIC.length)]) }
  }

private fun randomDigits(random: Random, length: Int): String =
  buildString(length) {
    repeat(length) { append(('0' + random.nextInt(10))) }
  }

/**
 * Read the prepared gadget's current identity. Used to capture the session
 * baseline before the first ATTACKMODE can change it.
 */
internal fun buildAttackModeIdentityReadScript(gadgetDir: String): String = """
  set -e
  B=""
  for base in /config/usb_gadget /sys/kernel/config/usb_gadget; do
    if [ -d "${'$'}base" ]; then B="${'$'}base"; break; fi
  done
  [ -n "${'$'}B" ]
  G="${'$'}B/$gadgetDir"
  D="${'$'}G/strings/0x409"
  [ -d "${'$'}D" ] || D=${'$'}(ls -d "${'$'}G"/strings/* 2>/dev/null | head -n 1)
  printf 'vid=%s\n' "${'$'}(cat "${'$'}G/idVendor" 2>/dev/null || true)"
  printf 'pid=%s\n' "${'$'}(cat "${'$'}G/idProduct" 2>/dev/null || true)"
  [ -n "${'$'}D" ] || exit 0
  printf 'man=%s\n' "${'$'}(cat "${'$'}D/manufacturer" 2>/dev/null || true)"
  printf 'prod=%s\n' "${'$'}(cat "${'$'}D/product" 2>/dev/null || true)"
  printf 'ser=%s\n' "${'$'}(cat "${'$'}D/serialnumber" 2>/dev/null || true)"
""".trimIndent()

internal fun parseAttackModeIdentitySnapshot(output: String): AttackModeIdentity? {
  val fields = HashMap<String, String>()
  for (line in output.lineSequence()) {
    val split = line.indexOf('=')
    if (split <= 0) continue
    fields[line.substring(0, split).trim()] = line.substring(split + 1)
  }
  val vid = parseAttackModeHex(fields["vid"] ?: return null) ?: return null
  val pid = parseAttackModeHex(fields["pid"] ?: return null) ?: return null
  fun text(key: String, fallback: String): String =
    fields[key]?.trim()?.takeIf { it.isNotEmpty() } ?: fallback
  return AttackModeIdentity(
    vid = vid,
    pid = pid,
    manufacturer = text("man", "USB Input Device"),
    product = text("prod", "USB Input Device"),
    serial = text("ser", "111111111111"),
  )
}

/**
 * Write an ATTACKMODE identity to the prepared gadget.
 *
 * With [reconnect] the port is disconnected first and reconnected after the
 * descriptors are written, so the host re-enumerates with the new identity.
 * Without it the descriptors are only updated; the caller keeps the current
 * connection state (used when disarming while the cable may still be attached).
 */
internal fun buildAttackModeIdentityUsbScript(
  gadgetDir: String,
  udcHint: String,
  identity: AttackModeIdentity,
  reconnect: Boolean = true,
  storage: Boolean = false,
  storageImage: String = "",
): String {
  val vid = String.format(Locale.US, "0x%04x", identity.vid and 0xFFFF)
  val pid = String.format(Locale.US, "0x%04x", identity.pid and 0xFFFF)
  val writes = """
    printf '%s\n' '$vid' > "${'$'}G/idVendor"
    printf '%s\n' '$pid' > "${'$'}G/idProduct"
    printf '%s\n' ${Configfs.shEscape(identity.manufacturer)} > "${'$'}D/manufacturer"
    printf '%s\n' ${Configfs.shEscape(identity.product)} > "${'$'}D/product"
    printf '%s\n' ${Configfs.shEscape(identity.serial)} > "${'$'}D/serialnumber"
  """.trimIndent()
  if (!reconnect) {
    // Descriptor-only update. Link changes need the gadget unbound, so the
    // storage state is deliberately untouched on this path.
    return """
      set -e
      B=""
      for base in /config/usb_gadget /sys/kernel/config/usb_gadget; do
        if [ -d "${'$'}base" ]; then B="${'$'}base"; break; fi
      done
      [ -n "${'$'}B" ]
      G="${'$'}B/$gadgetDir"
      D="${'$'}G/strings/0x409"
      if [ ! -d "${'$'}D" ]; then
        D=${'$'}(ls -d "${'$'}G"/strings/* 2>/dev/null | head -n 1)
      fi
      [ -n "${'$'}D" ]
      $writes
      echo baseline_written
    """.trimIndent()
  }
  val body = """
    D="${'$'}G/strings/0x409"
    if [ ! -d "${'$'}D" ]; then
      D=${'$'}(ls -d "${'$'}G"/strings/* 2>/dev/null | head -n 1)
    fi
    [ -n "${'$'}D" ]
    $writes
    ${storageLunBlock(storage, storageImage)}
  """.trimIndent()
  return buildAttackModeReenumerateScript(gadgetDir, udcHint, "identity", body)
}

/** Attach or detach the file-backed storage LUN without touching identity. */
internal fun buildAttackModeStorageScript(
  gadgetDir: String,
  udcHint: String,
  storage: Boolean,
  storageImage: String = "",
): String = buildAttackModeReenumerateScript(
  gadgetDir,
  udcHint,
  "storage",
  storageLunBlock(storage, storageImage),
)

/**
 * Configfs mass-storage operations, run while the gadget is unbound. The
 * function name is TapDucky-specific so Android's stock mass_storage function
 * and its backing files are never touched.
 *
 * The kernel writes the backing file from a workqueue, which SELinux forbids
 * on the app's private data. The manager stages a working copy under
 * /data/local/tmp before this script runs and folds it back after the LUN is
 * closed, keeping the USB-critical section short.
 */
private fun storageLunBlock(storage: Boolean, image: String): String {
  val work = Configfs.shEscape(image)
  val action = if (storage) {
    """
    WORK=$work
    [ -n "${'$'}WORK" ] || exit 1
    [ -f "${'$'}WORK" ] || exit 1
    [ -d "${'$'}FS" ] || mkdir "${'$'}FS"
    printf '1\n' > "${'$'}FS/lun.0/removable" 2>/dev/null || true
    printf '0\n' > "${'$'}FS/lun.0/ro" 2>/dev/null || true
    printf '0\n' > "${'$'}FS/lun.0/cdrom" 2>/dev/null || true
    [ "${'$'}(cat "${'$'}FS/lun.0/ro" 2>/dev/null)" = "0" ] || exit 1
    printf '%s' "${'$'}WORK" > "${'$'}FS/lun.0/file" 2>/dev/null || true
    [ "${'$'}(cat "${'$'}FS/lun.0/file" 2>/dev/null)" = "${'$'}WORK" ] || exit 1
    if [ ! -L "${'$'}C/mass_storage.tapducky" ]; then
      LINK_TRIES=0
      while [ ! -L "${'$'}C/mass_storage.tapducky" ]; do
        if ln -s "${'$'}FS" "${'$'}C/mass_storage.tapducky" 2>/dev/null; then
          break
        fi
        # A vendor USB state machine may have re-bound the gadget; unbind and
        # retry the config link instead of failing the whole ATTACKMODE.
        echo '' > "${'$'}G/UDC" 2>/dev/null || true
        LINK_TRIES=$((LINK_TRIES + 1))
        [ "${'$'}LINK_TRIES" -lt 5 ] || exit 1
      done
    fi
    """.trimIndent()
  } else {
    """
    if [ -L "${'$'}C/mass_storage.tapducky" ]; then
      rm "${'$'}C/mass_storage.tapducky"
    fi
    if [ -d "${'$'}FS" ]; then
      printf '\n' > "${'$'}FS/lun.0/file" 2>/dev/null || true
    fi
    """.trimIndent()
  }
  return """
    FS="${'$'}G/functions/mass_storage.tapducky"
    C=${'$'}(ls -d "${'$'}G"/configs/* 2>/dev/null | head -n 1)
    [ -n "${'$'}C" ] || exit 1
    $action
  """.trimIndent()
}

/** Shared unbind → body → bind-with-retries skeleton for mode changes. */
private fun buildAttackModeReenumerateScript(
  gadgetDir: String,
  udcHint: String,
  tag: String,
  body: String,
): String = """
  set -e
  B=""
  for base in /config/usb_gadget /sys/kernel/config/usb_gadget; do
    if [ -d "${'$'}base" ]; then B="${'$'}base"; break; fi
  done
  [ -n "${'$'}B" ]
  G="${'$'}B/$gadgetDir"
  U=${'$'}(cat "${'$'}G/UDC" 2>/dev/null || true)
  [ -n "${'$'}U" ] || U='$udcHint'
  MODE=udc
  SC="/sys/class/udc/${'$'}U/soft_connect"
  if [ -n "${'$'}U" ] && [ -e "${'$'}SC" ] && printf disconnect > "${'$'}SC" 2>/dev/null; then
    MODE=soft
  fi
  cleanup() {
    rc=${'$'}?
    trap - EXIT
    if [ "${'$'}rc" -ne 0 ]; then
      if [ -z "${'$'}(cat "${'$'}G/UDC" 2>/dev/null)" ]; then
        BIND='$udcHint'
        [ -n "${'$'}BIND" ] || BIND="${'$'}U"
        [ -n "${'$'}BIND" ] || exit "${'$'}rc"
        printf '%s' "${'$'}BIND" > "${'$'}G/UDC" 2>/dev/null || true
      fi
      if [ "${'$'}MODE" = "soft" ]; then
        printf connect > "${'$'}SC" 2>/dev/null || true
      fi
    fi
    exit "${'$'}rc"
  }
  trap cleanup EXIT
  echo '' > "${'$'}G/UDC"
  $body
  BIND='$udcHint'
  [ -n "${'$'}BIND" ] || BIND="${'$'}U"
  [ -n "${'$'}BIND" ] || exit 1
  TRIES=0
  while :; do
    if [ -n "${'$'}(cat "${'$'}G/UDC" 2>/dev/null)" ]; then
      echo '' > "${'$'}G/UDC"
    fi
    if printf '%s' "${'$'}BIND" > "${'$'}G/UDC" 2>/dev/null; then
      break
    fi
    TRIES=$((TRIES + 1))
    [ "${'$'}TRIES" -lt 5 ] || exit 1
  done
  [ "${'$'}(cat "${'$'}G/UDC" 2>/dev/null)" = "${'$'}BIND" ] || exit 1
  if [ "${'$'}MODE" = "soft" ]; then
    printf connect > "${'$'}SC" 2>/dev/null || true
  fi
  echo "reenumerated:$tag:${'$'}BIND"
""".trimIndent()
