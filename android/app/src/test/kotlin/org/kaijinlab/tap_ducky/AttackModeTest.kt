package org.kaijinlab.tap_ducky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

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
    val storage = parseAttackModeSpec(listOf("STORAGE"), 1)
    assertTrue(storage.wantStorage)
    assertTrue(!storage.unsupportedComposite)
    val composite = parseAttackModeSpec(listOf("HID", "STORAGE"), 1)
    assertTrue(composite.wantHid)
    assertTrue(composite.wantStorage)
    for (token in listOf("SERIAL", "RNDIS", "RNDIS_1280", "ECM_ETHERNET")) {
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

  @Test
  fun identityDefaultsToTheSessionBaseline() {
    val spec = parseAttackModeSpec(listOf("HID"), 1)
    val identity = resolveAttackModeIdentity(spec, baseline, 1, { null })
    assertEquals(baseline, identity)
  }

  @Test
  fun zeroVidAndPidKeepTheBaseline() {
    val spec = parseAttackModeSpec(listOf("HID", "VID_0", "PID_0x0000"), 1)
    val identity = resolveAttackModeIdentity(spec, baseline, 1, { null })
    assertEquals(baseline.vid, identity.vid)
    assertEquals(baseline.pid, identity.pid)
  }

  @Test
  fun identityOperandsResolveVariables() {
    val spec = parseAttackModeSpec(listOf("VID_\$V", "PID_\$P"), 1)
    val values = mapOf("\$V" to 0xABCD, "\$P" to 0)
    val identity = resolveAttackModeIdentity(spec, baseline, 1, { values[it] })
    assertEquals(0xABCD, identity.vid)
    assertEquals(baseline.pid, identity.pid)
  }

  @Test
  fun undefinedOrOutOfRangeVariablesAreErrors() {
    val undefined = parseAttackModeSpec(listOf("VID_\$MISSING"), 4)
    val error = assertThrows(IllegalArgumentException::class.java) {
      resolveAttackModeIdentity(undefined, baseline, 4, { null })
    }
    assertTrue(error.message?.contains("not defined") == true)

    val outOfRange = parseAttackModeSpec(listOf("PID_\$BIG"), 2)
    val rangeError = assertThrows(IllegalArgumentException::class.java) {
      resolveAttackModeIdentity(outOfRange, baseline, 2, { 0x10000 })
    }
    assertTrue(rangeError.message?.contains("out of range") == true)
  }

  @Test
  fun randomOperandsUseDocumentedShapes() {
    val spec = parseAttackModeSpec(
      listOf("VID_RANDOM", "PID_RANDOM", "MAN_RANDOM", "PROD_RANDOM", "SERIAL_RANDOM"),
      1,
    )
    val identity = resolveAttackModeIdentity(spec, baseline, 1, { null }, Random(1234))
    assertTrue(identity.vid in 1..0xFFFE)
    assertTrue(identity.pid in 1..0xFFFE)
    assertTrue(identity.manufacturer.matches(Regex("[A-Za-z0-9]{12}")))
    assertTrue(identity.product.matches(Regex("[A-Za-z0-9]{12}")))
    assertTrue(identity.serial.matches(Regex("[0-9]{12}")))
  }

  @Test
  fun identityScriptRewritesDescriptorsAndReenumerates() {
    val identity = AttackModeIdentity(0x1234, 0x5678, "Acme", "Keyboard", "ABC123")
    val script = buildAttackModeIdentityUsbScript("g1", "16751000.usb0", identity)
    assertTrue(script.contains("printf '%s\\n' '0x1234' > \"\$G/idVendor\""))
    assertTrue(script.contains("printf '%s\\n' '0x5678' > \"\$G/idProduct\""))
    assertTrue(script.contains("> \"\$D/manufacturer\""))
    assertTrue(script.contains("> \"\$D/product\""))
    assertTrue(script.contains("> \"\$D/serialnumber\""))
    assertTrue(script.contains("printf disconnect > \"\$SC\""))
    assertTrue(script.contains("printf connect > \"\$SC\""))
    assertTrue(script.contains("trap cleanup EXIT"))
    assertTrue(script.contains("echo '' > \"\$G/UDC\""))
    assertTrue(script.contains("printf '%s' \"\$BIND\" > \"\$G/UDC\""))
    assertTrue(script.contains("reenumerated:identity:\$BIND"))
  }

  @Test
  fun identityWriteOnlyScriptLeavesThePortConnected() {
    val identity = AttackModeIdentity(0x1234, 0x5678, "Acme", "Keyboard", "ABC123")
    val script = buildAttackModeIdentityUsbScript("g1", "16751000.usb0", identity, reconnect = false)
    assertTrue(script.contains("> \"\$G/idVendor\""))
    assertTrue(!script.contains("printf disconnect"))
    assertTrue(!script.contains("MODE=udc"))
  }

  @Test
  fun identityScriptShellEscapesStringDescriptors() {
    val identity = AttackModeIdentity(0x1234, 0x5678, "Ac'me", "Key board", "ABC")
    val script = buildAttackModeIdentityUsbScript("g1", "udc0", identity, reconnect = false)
    assertTrue(script.contains("'Ac'\"'\"'me'"))
    assertTrue(script.contains("'Key board'"))
  }

  @Test
  fun identitySnapshotParsesConfigfsValuesAndDefaults() {
    val parsed = parseAttackModeIdentitySnapshot(
      "vid=0x339b\npid=0x201c\nman=KaijinLab\nprod=TapDucky\nser=TD-1\n",
    )
    assertEquals(AttackModeIdentity(0x339b, 0x201c, "KaijinLab", "TapDucky", "TD-1"), parsed)

    val defaults = parseAttackModeIdentitySnapshot("vid=1\npid=2\n")
    assertEquals(AttackModeIdentity(1, 2, "USB Input Device", "USB Input Device", "111111111111"), defaults)
    assertNull(parseAttackModeIdentitySnapshot("man=Only\n"))
  }

  @Test
  fun identityScriptCanAttachTheStorageLun() {
    val identity = AttackModeIdentity(0x339b, 0x201c, "HONOR", "LDY-AN00", "SER")
    val script = buildAttackModeIdentityUsbScript(
      "g1",
      "16751000.usb0",
      identity,
      storage = true,
      storageImage = "/data/local/tmp/tapducky-storage.img",
    )
    assertTrue(script.contains("FS=\"\$G/functions/mass_storage.tapducky\""))
    assertTrue(script.contains("WORK='/data/local/tmp/tapducky-storage.img'"))
    assertTrue(script.contains("[ -f \"\$WORK\" ] || exit 1"))
    assertTrue(script.contains("printf '%s' \"\$WORK\" > \"\$FS/lun.0/file\""))
    assertTrue(script.contains("[ \"\$(cat \"\$FS/lun.0/ro\" 2>/dev/null)\" = \"0\" ] || exit 1"))
    assertTrue(script.contains("while [ ! -L \"\$C/mass_storage.tapducky\" ]"))
    assertTrue(script.contains("ln -s \"\$FS\" \"\$C/mass_storage.tapducky\""))
    assertTrue(script.contains("reenumerated:identity:\$BIND"))
  }

  @Test
  fun storageScriptCanDetachTheLunWithoutIdentityWrites() {
    val script = buildAttackModeStorageScript(
      "g1",
      "16751000.usb0",
      storage = false,
      storageImage = "/data/local/tmp/tapducky-storage.img",
    )
    assertTrue(script.contains("rm \"\$C/mass_storage.tapducky\""))
    assertTrue(script.contains("printf '\\n' > \"\$FS/lun.0/file\""))
    assertTrue(!script.contains("idVendor"))
    assertTrue(script.contains("reenumerated:storage:\$BIND"))
  }

  @Test
  fun identityJsonRoundTripsForPersistedRecovery() {
    val identity = AttackModeIdentity(0x1234, 0x5678, "Acme Corp", "Key board", "SER 1")
    assertEquals(identity, parseAttackModeIdentityJson(identity.toJsonString()))
    assertNull(parseAttackModeIdentityJson(null))
    assertNull(parseAttackModeIdentityJson("{"))
  }

  private val baseline = AttackModeIdentity(0x046D, 0xC31C, "Logitech", "Keyboard", "123456789012")
}
