package org.kaijinlab.tap_ducky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BleHostOsClassifierTest {
  private fun fingerprint(
    timeout: Int? = null,
    latency: Int = 0,
    status: Int = 0,
    addressType: Int = 0,
    writesSeen: Boolean = true,
    sinceLastWriteMs: Long = BleHostOsClassifier.SETTLE_MS,
    apple: Boolean = false,
    historicalMaxTimeout: Int = 0,
    updates: List<BleHostOsClassifier.LinkUpdate> = timeout?.let {
      listOf(BleHostOsClassifier.LinkUpdate(12, latency, it, status))
    } ?: emptyList(),
  ) = BleHostOsClassifier.Fingerprint(
    connected = true,
    addressType = addressType,
    updates = updates,
    writesSeen = writesSeen,
    sinceLastWriteMs = sinceLastWriteMs,
    applePowerStateSubscribed = apple,
    historicalMaxTimeout = historicalMaxTimeout,
  )

  @Test
  fun historicalTimeoutKeepsWindowsAfterShortRenegotiation() {
    assertEquals(
      BleHostOs.WINDOWS,
      BleHostOsClassifier.classify(fingerprint(timeout = 200, historicalMaxTimeout = 960)),
    )
    assertEquals(
      BleHostOs.CHROMEOS,
      BleHostOsClassifier.classify(fingerprint(timeout = 200)),
    )
  }

  @Test
  fun appleHostsSplitByLatencyAndAddressType() {
    assertEquals(
      BleHostOs.IOS,
      BleHostOsClassifier.classify(fingerprint(apple = true, timeout = 800, latency = 2)),
    )
    assertEquals(
      BleHostOs.IOS,
      BleHostOsClassifier.classify(fingerprint(apple = true, addressType = 1)),
    )
    assertEquals(
      BleHostOs.MACOS,
      BleHostOsClassifier.classify(fingerprint(apple = true)),
    )
    assertEquals(
      BleHostOs.MACOS,
      BleHostOsClassifier.classify(fingerprint(apple = true, timeout = 800)),
    )
  }

  @Test
  fun nonAppleHostsSplitBySupervisionTimeout() {
    // Measured Windows 11 host: public address, accepted 9.6 s supervision.
    assertEquals(
      BleHostOs.WINDOWS,
      BleHostOsClassifier.classify(fingerprint(timeout = 960, addressType = 0)),
    )
    assertEquals(BleHostOs.WINDOWS, BleHostOsClassifier.classify(fingerprint(timeout = 800)))
    assertEquals(BleHostOs.WINDOWS, BleHostOsClassifier.classify(fingerprint(timeout = 1200)))
    assertEquals(BleHostOs.ANDROID, BleHostOsClassifier.classify(fingerprint(timeout = 400)))
    assertEquals(BleHostOs.ANDROID, BleHostOsClassifier.classify(fingerprint(timeout = 799)))
    assertEquals(BleHostOs.CHROMEOS, BleHostOsClassifier.classify(fingerprint(timeout = 100)))
    assertEquals(BleHostOs.CHROMEOS, BleHostOsClassifier.classify(fingerprint(timeout = 399)))
    assertEquals(BleHostOs.LINUX, BleHostOsClassifier.classify(fingerprint(timeout = 99)))
  }

  @Test
  fun rejectedUpdatesDoNotSteerTheDecision() {
    assertNull(
      BleHostOsClassifier.classify(
        fingerprint(
          updates = listOf(BleHostOsClassifier.LinkUpdate(12, 0, 800, 1)),
        ),
      ),
    )
    assertEquals(
      BleHostOs.LINUX,
      BleHostOsClassifier.classify(
        fingerprint(
          updates = listOf(
            BleHostOsClassifier.LinkUpdate(12, 0, 800, 1),
            BleHostOsClassifier.LinkUpdate(12, 0, 50, 0),
          ),
        ),
      ),
    )
  }

  @Test
  fun waitsForTheAppleSettleWindowAndForWrites() {
    assertNull(
      BleHostOsClassifier.classify(
        fingerprint(timeout = 800, sinceLastWriteMs = BleHostOsClassifier.SETTLE_MS - 1),
      ),
    )
    assertNull(BleHostOsClassifier.classify(fingerprint(timeout = 800, writesSeen = false)))
    assertNull(BleHostOsClassifier.classify(fingerprint(updates = emptyList())))
    assertNull(BleHostOsClassifier.classify(null))
  }

  @Test
  fun unknownHostsStayUnknown() {
    assertNull(
      BleHostOsClassifier.classify(
        BleHostOsClassifier.Fingerprint(
          connected = false,
          addressType = 0,
          updates = emptyList(),
          writesSeen = true,
          sinceLastWriteMs = Long.MAX_VALUE,
          applePowerStateSubscribed = false,
        ),
      ),
    )
  }

  @Test
  fun classifierNamesResolveToDuckyScriptValues() {
    assertEquals(1, DuckyScriptHostOs.encode(BleHostOs.WINDOWS.name))
    assertEquals(2, DuckyScriptHostOs.encode(BleHostOs.MACOS.name))
    assertEquals(3, DuckyScriptHostOs.encode(BleHostOs.LINUX.name))
    assertEquals(4, DuckyScriptHostOs.encode(BleHostOs.ANDROID.name))
    assertEquals(5, DuckyScriptHostOs.encode(BleHostOs.IOS.name))
    assertEquals(6, DuckyScriptHostOs.encode(BleHostOs.CHROMEOS.name))
  }
}
