package org.kaijinlab.tap_ducky

/**
 * Host OS classifier for HID over GATT.
 *
 * This is a direct port of the measured classifier in the DuckyScript 3.0
 * Flipper application (helpers/ducky_ble_classify.[ch]). The GATT client's
 * observable fingerprint separates the hosts:
 *
 * - Apple hosts subscribe to the Battery Power State (0x2A1A) CCCD after the
 *   battery/report writes every other measured host performs. A positive
 *   connection latency, or a random peer address with no accepted connection
 *   update, identifies iOS; the remaining Apple hosts are macOS.
 * - The other hosts are separated by the negotiated supervision timeout:
 *   >= 8 s Windows, 4-8 s Android, 1-4 s ChromeOS, < 1 s Linux.
 *
 * Android does not expose the initial LE connection parameters to a GATT
 * server. The fingerprint therefore contains the link updates delivered to
 * BluetoothGattServerCallback.onConnectionUpdated; a host that never updates
 * the link remains UNKNOWN. Treat every result as provisional.
 */
internal object BleHostOsClassifier {
  /** Wait for a slow Apple Power State write after the last observed write. */
  const val SETTLE_MS = 300L

  /**
   * Stop waiting for a decisive fingerprint this long after connection.
   * DETECT_OS waits up to 10 s; a Windows HID host can take several seconds
   * to request its connection parameters and subscribe, so keep the window
   * nearly as long.
   */
  const val WINDOW_MS = 9_000L

  /** BluetoothDevice.ADDRESS_TYPE_RANDOM; kept numeric to stay unit-testable. */
  private const val ADDRESS_TYPE_RANDOM = 1

  data class LinkUpdate(
    val interval: Int,
    val latency: Int,
    val timeout: Int,
    val status: Int,
  )

  data class Fingerprint(
    val connected: Boolean,
    val addressType: Int,
    val updates: List<LinkUpdate>,
    val writesSeen: Boolean,
    val sinceLastWriteMs: Long,
    val applePowerStateSubscribed: Boolean,
    /**
     * Highest accepted supervision timeout seen for this bonded host in an
     * earlier connection. A host may renegotiate a shorter timeout after a
     * reconnect (Windows was observed at 2 s after earlier 9.6 s updates);
     * the OS does not change, so the historical maximum is the stable signal.
     */
    val historicalMaxTimeout: Int = 0,
  )

  fun classify(fingerprint: Fingerprint?): BleHostOs? {
    if (fingerprint == null || !fingerprint.connected) return null

    var maxTimeout = 0
    var hasLatency = false
    var validUpdates = 0
    for (update in fingerprint.updates) {
      // A rejected connection update never became the active link parameters.
      if (update.status != 0) continue
      validUpdates++
      if (update.timeout > maxTimeout) maxTimeout = update.timeout
      if (update.latency > 0) hasLatency = true
    }
    if (fingerprint.historicalMaxTimeout > maxTimeout) {
      maxTimeout = fingerprint.historicalMaxTimeout
    }

    if (fingerprint.applePowerStateSubscribed) {
      return if (hasLatency ||
        (fingerprint.addressType == ADDRESS_TYPE_RANDOM && validUpdates == 0)
      ) {
        BleHostOs.IOS
      } else {
        BleHostOs.MACOS
      }
    }

    if (!fingerprint.writesSeen) return null
    if (fingerprint.sinceLastWriteMs < SETTLE_MS) return null

    return when {
      maxTimeout >= 800 -> BleHostOs.WINDOWS
      maxTimeout >= 400 -> BleHostOs.ANDROID
      maxTimeout >= 100 -> BleHostOs.CHROMEOS
      maxTimeout > 0 -> BleHostOs.LINUX
      else -> null
    }
  }
}

/** Host OS values are script-visible through DuckyScriptHostOs.encode(). */
internal enum class BleHostOs { WINDOWS, MACOS, LINUX, CHROMEOS, ANDROID, IOS }
