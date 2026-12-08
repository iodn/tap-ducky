package org.kaijinlab.tap_ducky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AttackModeTest {
  @Test
  fun acceptsDocumentedIdentityOperands() {
    val spec = parseAttackModeSpec(
      listOf("HID", "VID_1234", "PID_0x5678", "MAN_Acme", "PROD_Keyboard", "SERIAL_ABC123"),
      7,
    )
    assertTrue(spec.wantHid)
    assertEquals(0x1234, spec.vid)
    assertEquals(0x5678, spec.pid)
    assertEquals("Acme", spec.manufacturer)
    assertEquals("Keyboard", spec.product)
    assertEquals("ABC123", spec.serial)
  }

  @Test
  fun acceptsRandomIdentityOperands() {
    val spec = parseAttackModeSpec(
      listOf("VID_RANDOM", "PID_RANDOM", "MAN_RANDOM", "PROD_RANDOM", "SERIAL_RANDOM"),
      1,
    )
    assertTrue(spec.vidRandom)
    assertTrue(spec.pidRandom)
    assertTrue(spec.manufacturerRandom)
    assertTrue(spec.productRandom)
    assertTrue(spec.serialRandom)
    assertNull(spec.vid)
    assertNull(spec.pid)
  }

  @Test
  fun lastIdentityOperandWins() {
    val numeric = parseAttackModeSpec(listOf("VID_1234", "VID_5678"), 1)
    assertEquals(0x5678, numeric.vid)
    val randomThenNumeric = parseAttackModeSpec(listOf("VID_RANDOM", "VID_1234"), 1)
    assertEquals(0x1234, randomThenNumeric.vid)
    assertEquals(false, randomThenNumeric.vidRandom)
  }

  @Test
  fun acceptsVariablesAndCaseInsensitiveSpellings() {
    val spec = parseAttackModeSpec(listOf("hid", "vid_\$MYVID", "pid_0xAbCd"), 3)
    assertTrue(spec.wantHid)
    assertEquals("\$MYVID", spec.vidVariable)
    assertEquals(0xABCD, spec.pid)
  }

  @Test
  fun acceptsOffAndUnsupportedCompositeModes() {
    val off = parseAttackModeSpec(listOf("OFF"), 1)
    assertTrue(off.wantOff)
    for (token in listOf("STORAGE", "SERIAL", "RNDIS", "RNDIS_1280", "ECM_ETHERNET")) {
      val spec = parseAttackModeSpec(listOf(token), 1)
      assertTrue(token, spec.unsupportedComposite)
    }
  }

  @Test
  fun rejectsUnknownAndMalformedOperands() {
    for (token in listOf("BOGUS", "VID_ZZZZ", "VID_12345", "VID_", "PID_0x", "PID_10000")) {
      val error = assertThrows(IllegalArgumentException::class.java) {
        parseAttackModeSpec(listOf(token), 5)
      }
      assertTrue(token, error.message?.contains("Line 5:") == true)
    }
  }

  @Test
  fun parserValidatesAttackModeLines() {
    val commands = DuckyScriptParser().parse("ATTACKMODE HID VID_1234")
    assertEquals(CommandType.ATTACKMODE, commands.single().type)
    assertEquals(listOf("HID", "VID_1234"), commands.single().args)
    val error = assertThrows(IllegalArgumentException::class.java) {
      DuckyScriptParser().parse("ATTACKMODE BOGUS")
    }
    assertTrue(error.message?.contains("unsupported ATTACKMODE token") == true)
  }

  @Test
  fun detachScriptPrefersSoftConnectAndKeepsUdcFallback() {
    val script = buildAttackModeUsbScript(detached = true, gadgetDir = "g1", udcHint = "16751000.usb0")
    assertTrue(script.contains("printf disconnect > \"/sys/class/udc/\$U/soft_connect\""))
    assertTrue(script.contains("echo \"soft_connect:disconnect:\$U\""))
    assertTrue(script.contains("echo '' > \"\$G/UDC\""))
    assertTrue(script.contains("G=\"\$B/g1\""))
  }

  @Test
  fun reconnectScriptAcceptsAnAlreadyBoundGadget() {
    val script = buildAttackModeUsbScript(detached = false, gadgetDir = "g1", udcHint = "16751000.usb0")
    assertTrue(script.contains("printf connect > \"/sys/class/udc/\$U/soft_connect\""))
    assertTrue(script.contains("echo \"already_bound:\$V\""))
    assertTrue(script.contains("printf '%s' '16751000.usb0' > \"\$G/UDC\""))
  }

  @Test
  fun reconnectScriptFallsBackToTheHintWhenConfigfsIsEmpty() {
    val script = buildAttackModeUsbScript(detached = false, gadgetDir = "", udcHint = "16751000.usb0")
    assertTrue(script.contains("U=\$(cat \"\$G/UDC\" 2>/dev/null || true)"))
    assertTrue(script.contains("[ -n \"\$U\" ] || U='16751000.usb0'"))
    assertTrue(script.contains("[ -n '16751000.usb0' ] || exit 1"))
  }
}
