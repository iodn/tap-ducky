package org.kaijinlab.tap_ducky

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleHidSpecTest {
  private data class HidItem(val type: Int, val tag: Int, val data: IntArray)

  private fun parseReportMap(bytes: ByteArray): List<HidItem> {
    val items = ArrayList<HidItem>()
    var offset = 0
    while (offset < bytes.size) {
      val prefix = bytes[offset].toInt() and 0xFF
      if (prefix == 0xFE) {
        // Long item: 0xFE, data size, tag, data.
        assertTrue("truncated long item at $offset", offset + 3 <= bytes.size)
        val size = bytes[offset + 1].toInt() and 0xFF
        val tag = bytes[offset + 2].toInt() and 0xFF
        assertTrue("truncated long item data at $offset", offset + 3 + size <= bytes.size)
        items.add(HidItem(type = 3, tag = tag, data = intArrayOf()))
        offset += 3 + size
        continue
      }
      val sizeCode = prefix and 0x03
      val size = when (sizeCode) {
        0 -> 0
        1 -> 1
        2 -> 2
        else -> 4
      }
      val type = (prefix ushr 2) and 0x03
      val tag = (prefix ushr 4) and 0x0F
      assertTrue("truncated item at $offset", offset + 1 + size <= bytes.size)
      val data = IntArray(size) { index -> bytes[offset + 1 + index].toInt() and 0xFF }
      items.add(HidItem(type, tag, data))
      offset += 1 + size
    }
    assertEquals("report map must parse exactly", bytes.size, offset)
    return items
  }

  @Test
  fun reportMapIsStructuredWithTheKeyboardConsumerAndMouseReportIds() {
    val items = parseReportMap(BleHidSpec.REPORT_MAP)
    val reportIds = items
      .filter { it.type == 1 && it.tag == 8 }
      .map { it.data.single() }
    assertEquals(listOf(1, 2, 3), reportIds)

    val inputs = items.count { it.type == 0 && it.tag == 8 }
    val outputs = items.count { it.type == 0 && it.tag == 9 }
    val collections = items.count { it.type == 0 && it.tag == 10 }
    val endCollections = items.count { it.type == 0 && it.tag == 12 }
    assertTrue("keyboard/consumer/mouse input fields", inputs >= 4)
    assertEquals("keyboard LED output plus padding", 2, outputs)
    assertEquals("collections are balanced", collections, endCollections)
  }

  @Test
  fun reportIdsAreInsideTheirApplicationCollections() {
    // Windows' HID parser rejects Report ID items that appear before the
    // collection they qualify; the Flipper HID profile places them inside.
    val items = parseReportMap(BleHidSpec.REPORT_MAP)
    var depth = 0
    var reportIds = 0
    for (item in items) {
      when {
        item.type == 0 && item.tag == 10 -> depth++
        item.type == 0 && item.tag == 12 -> depth--
        item.type == 1 && item.tag == 8 -> {
          assertTrue("Report ID must follow its collection open", depth > 0)
          reportIds++
        }
      }
    }
    assertEquals(3, reportIds)
  }

  @Test
  fun batteryServiceUuidsArePresent() {
    assertEquals(
      "0000180f-0000-1000-8000-00805f9b34fb",
      BleHidSpec.BATTERY_SERVICE.toString(),
    )
    assertEquals(
      "00002a19-0000-1000-8000-00805f9b34fb",
      BleHidSpec.BATTERY_LEVEL_CHARACTERISTIC.toString(),
    )
    assertEquals(
      "00002a1a-0000-1000-8000-00805f9b34fb",
      BleHidSpec.BATTERY_POWER_STATE_CHARACTERISTIC.toString(),
    )
  }

  @Test
  fun batteryPowerStateUsesTheSpecBitLayout() {
    val charging = BleHidSpec.batteryPowerStateBits(charging = true)
    assertEquals(0x03, charging and 0x03) // present
    assertEquals(0x08, charging and 0x0C) // not discharging
    assertEquals(0x30, charging and 0x30) // charging
    assertEquals(0x40, charging and 0xC0) // level not supported
    assertEquals(0x7B, charging)

    val discharging = BleHidSpec.batteryPowerStateBits(charging = false)
    assertEquals(0x0C, discharging and 0x0C) // discharging
    assertEquals(0x20, discharging and 0x30) // not charging
    assertEquals(0x6F, discharging)
  }

  @Test
  fun reportPayloadsMatchTheUsbHidReports() {
    val keyboard = BleHidSpec.keyboardPayload(
      HidSpec.MOD_LEFT_SHIFT or HidSpec.MOD_LEFT_GUI,
      listOf(0x04, 0x05),
    )
    assertEquals(8, keyboard.size)
    assertEquals((HidSpec.MOD_LEFT_SHIFT or HidSpec.MOD_LEFT_GUI).toByte(), keyboard[0])
    assertEquals(0x04.toByte(), keyboard[2])
    assertEquals(0x05.toByte(), keyboard[3])

    val boot = BleHidSpec.bootKeyboardPayload(0, listOf(0x28))
    assertArrayEquals(keyboardReport(0, listOf(0x28)), boot)

    val consumer = BleHidSpec.consumerPayload(0xCD)
    assertArrayEquals(byteArrayOf(0xCD.toByte(), 0x00), consumer)

    val mouse = BleHidSpec.mousePayload(0x01, -5, 7, -1)
    assertArrayEquals(
      byteArrayOf(0x01, 0xFB.toByte(), 0x07, 0xFF.toByte()),
      mouse,
    )
  }

  @Test
  fun ledOutputReportMapsTheThreeLockBits() {
    assertEquals(0b101, BleHidSpec.ledBits(byteArrayOf(0b101)))
    assertEquals(0x1F, BleHidSpec.ledBits(byteArrayOf(0xFF.toByte())))
    assertEquals(0, BleHidSpec.ledBits(byteArrayOf(0xE0.toByte())))
    assertNull(BleHidSpec.ledBits(ByteArray(0)))
  }

  @Test
  fun reportReferencesIdentifyTheReportAndType() {
    assertArrayEquals(
      byteArrayOf(1, 1),
      BleHidSpec.reportReference(
        BleHidSpec.REPORT_ID_KEYBOARD,
        BleHidSpec.REPORT_TYPE_INPUT,
      ),
    )
    assertArrayEquals(
      byteArrayOf(1, 2),
      BleHidSpec.reportReference(
        BleHidSpec.REPORT_ID_KEYBOARD,
        BleHidSpec.REPORT_TYPE_OUTPUT,
      ),
    )
  }

  @Test
  fun hidServiceUuidsUseTheBluetoothBaseUuid() {
    assertEquals(
      "00001812-0000-1000-8000-00805f9b34fb",
      BleHidSpec.HID_SERVICE.toString(),
    )
    assertEquals(
      "00002a4d-0000-1000-8000-00805f9b34fb",
      BleHidSpec.REPORT_CHARACTERISTIC.toString(),
    )
    assertEquals(
      "00002908-0000-1000-8000-00805f9b34fb",
      BleHidSpec.REPORT_REFERENCE_DESCRIPTOR.toString(),
    )
    assertEquals(4, BleHidSpec.HID_INFORMATION.size)
    assertEquals(0x11, BleHidSpec.HID_INFORMATION[0].toInt() and 0xFF)
    assertEquals(0x01, BleHidSpec.HID_INFORMATION[1].toInt() and 0xFF)
    assertEquals(0x02, BleHidSpec.HID_INFORMATION[3].toInt() and 0xFF)
  }

  @Test
  fun advertisedNameNormalizationFitsTheScanResponse() {
    assertEquals("TapDucky", BleHidSpec.normalizeDeviceName(null))
    assertEquals("TapDucky", BleHidSpec.normalizeDeviceName("   "))
    assertEquals("My Ducky", BleHidSpec.normalizeDeviceName("  My   Ducky "))
    val long = BleHidSpec.normalizeDeviceName("x".repeat(40))
    assertTrue(long.toByteArray(Charsets.UTF_8).size <= BleHidSpec.MAX_DEVICE_NAME_BYTES)
    val unicode = BleHidSpec.normalizeDeviceName("Ducky 🦆 pen")
    assertTrue(unicode.isNotEmpty())
    assertTrue(unicode.toByteArray(Charsets.UTF_8).size <= BleHidSpec.MAX_DEVICE_NAME_BYTES)
  }
}
