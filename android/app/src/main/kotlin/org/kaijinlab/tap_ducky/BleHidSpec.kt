package org.kaijinlab.tap_ducky

import java.util.UUID

/**
 * HID over GATT (HOGP) definitions for the Bluetooth LE transport.
 *
 * The report map exposes one keyboard report (ID 1, including the LED output),
 * one mouse report (ID 2) and one consumer-control report (ID 3), matching the
 * proven Flipper HID profile layout. Each Report ID item sits inside its
 * top-level application collection: Windows' HID parser rejects descriptors
 * that place Report ID items before the collection they describe. HOGP carries
 * the report payload in the Report characteristic value; the report ID lives in
 * the Report Reference descriptor (0x2908), never in the payload.
 */
internal object BleHidSpec {
  const val REPORT_ID_KEYBOARD = 1
  const val REPORT_ID_MOUSE = 2
  const val REPORT_ID_CONSUMER = 3

  const val REPORT_TYPE_INPUT = 1
  const val REPORT_TYPE_OUTPUT = 2

  const val DEVICE_NAME = "TapDucky"
  /** The local name must fit the BLE scan response (AD structure: 2 + bytes). */
  const val MAX_DEVICE_NAME_BYTES = 24
  const val MANUFACTURER_NAME = "TapDucky"
  const val MODEL_NUMBER = "TapDucky BLE HID"
  const val PNP_VENDOR_ID = 0x1D6B
  // Bump the product/version when the BLE HID database changes incompatibly:
  // Windows keys its cached HID device instance by VID/PID, and reusing the
  // old ID kept a failed driver node alive across report-map fixes.
  const val PNP_PRODUCT_ID = 0x0105
  const val PNP_VERSION = 0x0101

  val HID_SERVICE: UUID = uuid16(0x1812)
  val DEVICE_INFORMATION_SERVICE: UUID = uuid16(0x180A)
  val BATTERY_SERVICE: UUID = uuid16(0x180F)
  val BATTERY_LEVEL_CHARACTERISTIC: UUID = uuid16(0x2A19)
  val BATTERY_POWER_STATE_CHARACTERISTIC: UUID = uuid16(0x2A1A)
  val HID_INFORMATION_CHARACTERISTIC: UUID = uuid16(0x2A4A)
  val REPORT_MAP_CHARACTERISTIC: UUID = uuid16(0x2A4B)
  val CONTROL_POINT_CHARACTERISTIC: UUID = uuid16(0x2A4C)
  val REPORT_CHARACTERISTIC: UUID = uuid16(0x2A4D)
  val PROTOCOL_MODE_CHARACTERISTIC: UUID = uuid16(0x2A4E)
  val BOOT_KEYBOARD_INPUT_CHARACTERISTIC: UUID = uuid16(0x2A22)
  val BOOT_KEYBOARD_OUTPUT_CHARACTERISTIC: UUID = uuid16(0x2A32)
  val REPORT_REFERENCE_DESCRIPTOR: UUID = uuid16(0x2908)
  val CLIENT_CONFIGURATION_DESCRIPTOR: UUID = uuid16(0x2902)
  val MANUFACTURER_NAME_CHARACTERISTIC: UUID = uuid16(0x2A29)
  val MODEL_NUMBER_CHARACTERISTIC: UUID = uuid16(0x2A24)
  val PNP_ID_CHARACTERISTIC: UUID = uuid16(0x2A50)

  /** bcdHID 1.11, country 0, flags: normally connectable. */
  val HID_INFORMATION: ByteArray = byteArrayOf(0x11, 0x01, 0x00, 0x02)

  /** Keyboard (ID 1, input + LED output), consumer (ID 2), mouse (ID 3). */
  val REPORT_MAP: ByteArray = buildReportMap()

  fun reportReference(reportId: Int, reportType: Int): ByteArray =
    byteArrayOf(reportId.toByte(), reportType.toByte())

  /**
   * Trim, collapse whitespace, and cap the advertised name by UTF-8 bytes so
   * it fits the BLE scan response. An empty value restores the default.
   */
  fun normalizeDeviceName(raw: String?): String {
    val collapsed = raw?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
    if (collapsed.isEmpty()) return DEVICE_NAME
    val out = StringBuilder()
    var bytes = 0
    var index = 0
    while (index < collapsed.length) {
      val codePoint = collapsed.codePointAt(index)
      val chars = Character.toChars(codePoint)
      val text = String(chars)
      val size = text.toByteArray(Charsets.UTF_8).size
      if (bytes + size > MAX_DEVICE_NAME_BYTES) break
      out.append(text)
      bytes += size
      index += chars.size
    }
    return out.toString().ifEmpty { DEVICE_NAME }
  }

  fun keyboardPayload(modifiers: Int, keys: List<Int>): ByteArray =
    keyboardReport(modifiers, keys)

  fun bootKeyboardPayload(modifiers: Int, keys: List<Int>): ByteArray =
    keyboardReport(modifiers, keys)

  fun consumerPayload(usage: Int): ByteArray = byteArrayOf(
    (usage and 0xFF).toByte(),
    ((usage shr 8) and 0xFF).toByte(),
  )

  fun mousePayload(buttons: Int, dx: Int, dy: Int, wheel: Int): ByteArray = byteArrayOf(
    (buttons and 0xFF).toByte(),
    (dx.coerceIn(-127, 127) and 0xFF).toByte(),
    (dy.coerceIn(-127, 127) and 0xFF).toByte(),
    (wheel.coerceIn(-127, 127) and 0xFF).toByte(),
  )

  /** Keyboard LED output report: NumLock 0x01, CapsLock 0x02, ScrollLock 0x04. */
  fun ledBits(value: ByteArray): Int? =
    if (value.isEmpty()) null else value[0].toInt() and 0x1F

  /**
   * Battery Power State (0x2A1A) encoding from the Battery Service spec:
   * bits 0-1 present, 2-3 discharging, 4-5 charging, 6-7 level. Report the
   * level as "not supported"; the separate Battery Level carries the value.
   */
  fun batteryPowerStateBits(charging: Boolean): Int {
    val present = 0x03
    val discharging = if (charging) 0x08 else 0x0C
    val charge = if (charging) 0x30 else 0x20
    val levelUnsupported = 0x40
    return present or discharging or charge or levelUnsupported
  }

  fun uuid16(short: Int): UUID = UUID.fromString(
    String.format("0000%04x-0000-1000-8000-00805f9b34fb", short and 0xFFFF),
  )

  /**
   * Insert the Report ID global item after the collection it belongs to.
   * [afterCollectionOpen] is the length of the Usage Page, Usage and
   * Collection prefix: 6 bytes for keyboard/consumer, 10 bytes for the mouse
   * descriptor's application + physical collections.
   */
  private fun withReportId(
    descriptor: ByteArray,
    reportId: Int,
    afterCollectionOpen: Int,
  ): ByteArray {
    require(afterCollectionOpen in 1 until descriptor.size) { "invalid collection prefix" }
    val map = ByteArray(descriptor.size + 2)
    descriptor.copyInto(map, 0, 0, afterCollectionOpen)
    map[afterCollectionOpen] = 0x85.toByte()
    map[afterCollectionOpen + 1] = reportId.toByte()
    descriptor.copyInto(map, afterCollectionOpen + 2, afterCollectionOpen, descriptor.size)
    return map
  }

  private fun buildReportMap(): ByteArray =
    withReportId(HidSpec.KEYBOARD_REPORT_DESC, REPORT_ID_KEYBOARD, 6) +
      withReportId(HidSpec.MOUSE_REPORT_DESC, REPORT_ID_MOUSE, 10) +
      withReportId(HidSpec.CONSUMER_REPORT_DESC, REPORT_ID_CONSUMER, 6)
}
