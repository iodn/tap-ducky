package org.kaijinlab.tap_ducky

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.IdentityHashMap
import java.util.LinkedHashMap
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * HID over GATT peripheral for TapDucky.
 *
 * Android has no framework HID-device API for BLE, so this class builds the
 * HID service (0x1812) on a local GATT server and advertises it. Reports are
 * sent as notifications. The report payload excludes the report ID; the
 * Report Reference descriptor tells the host which report it is, as required
 * by the HID Service specification.
 *
 * All entry points are safe to call from the app's worker threads. GATT
 * callbacks arrive on a binder thread; state is guarded by [lock] and
 * [notificationLock].
 */
internal class BleHidServer(
  private val context: Context,
  private val log: LogBus,
  private val listener: Listener,
) {
  interface Listener {
    fun onBleStateChanged()
    fun onBleLedReport(bits: Int)
  }

  internal enum class ReportKind {
    KEYBOARD,
    CONSUMER,
    MOUSE,
    BOOT_KEYBOARD,
    BATTERY_LEVEL,
    BATTERY_POWER_STATE,
  }

  internal data class StartResult(val success: Boolean, val message: String)

  private data class ReportSlot(
    val kind: ReportKind,
    val reportId: Int,
    val characteristic: BluetoothGattCharacteristic,
    val cccd: BluetoothGattDescriptor,
  )

  private val main = Handler(Looper.getMainLooper())
  private val lock = Any()
  private val hostOsPreferences by lazy {
    context.getSharedPreferences("tapducky_ble_host_os", Context.MODE_PRIVATE)
  }
  private val notificationLock = Object()
  private val connected = LinkedHashMap<BluetoothDevice, MutableSet<ReportKind>>()
  private val slots = ArrayList<ReportSlot>()
  private val descriptors = IdentityHashMap<BluetoothGattDescriptor, ReportSlot>()
  private val reportReferences = IdentityHashMap<BluetoothGattDescriptor, ByteArray>()
  @Volatile private var keyboardOutputCharacteristic: BluetoothGattCharacteristic? = null
  @Volatile private var bootKeyboardOutputCharacteristic: BluetoothGattCharacteristic? = null
  @Volatile private var batteryLevelCharacteristic: BluetoothGattCharacteristic? = null
  @Volatile private var batteryPowerStateCharacteristic: BluetoothGattCharacteristic? = null

  private val linkUpdates = ArrayList<BleHostOsClassifier.LinkUpdate>()
  @Volatile private var connectedAt = 0L
  @Volatile private var linkAddressType = BluetoothDevice.ADDRESS_TYPE_UNKNOWN
  @Volatile private var hostWriteSeen = false
  @Volatile private var lastHostWriteAt = 0L
  @Volatile private var applePowerStateSubscribed = false
  @Volatile private var lastBatteryLevel = 100
  @Volatile private var lastPowerState = 0
  @Volatile private var lastReportedOs: BleHostOs? = null
  @Volatile private var batteryExecutor: ExecutorService? = null

  @Volatile private var stopped = true
  @Volatile private var registering = false
  private val startLock = Any()
  @Volatile private var server: BluetoothGattServer? = null
  @Volatile private var advertiser: BluetoothLeAdvertiser? = null
  @Volatile private var advertising = false
  @Volatile private var attackModePaused = false
  @Volatile private var sessionSuspended = false
  @Volatile private var protocolMode = 1 // 1 = report protocol, 0 = boot protocol
  @Volatile private var sessionDeviceName = BleHidSpec.DEVICE_NAME
  @Volatile private var adapterNameBefore: String? = null
  @Volatile private var adapterNameChanged = false
  @Volatile private var lastKeyboard = ByteArray(8)
  @Volatile private var lastBootKeyboard = ByteArray(8)
  @Volatile private var lastConsumer = ByteArray(2)
  @Volatile private var lastMouse = ByteArray(4)
  @Volatile private var lastLedBits = 0
  private val serviceAddedLatches = ConcurrentHashMap<UUID, CountDownLatch>()
  private val serviceAddedStatuses = ConcurrentHashMap<UUID, Int>()
  private var advertiseLatch: CountDownLatch? = null
  @Volatile private var advertiseFailure = -1
  private var notificationsPending = 0
  private var notificationFailures = 0
  private var receiverRegistered = false
  private var adapter: BluetoothAdapter? = null

  private val stateReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      when (intent.action) {
        BluetoothAdapter.ACTION_STATE_CHANGED -> {
          val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
          if (state == BluetoothAdapter.STATE_OFF) {
            log.logError("ble", "Bluetooth was turned off")
          }
          listener.onBleStateChanged()
        }
        BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
          val device = intent.parcelableDevice()
          val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
          if (device != null) {
            log.log("ble", "Bond state ${device.address}: ${bondStateName(bondState)}")
          }
          listener.onBleStateChanged()
        }
      }
    }
  }

  private val batteryReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (intent.action != Intent.ACTION_BATTERY_CHANGED) return
      val level = batteryPercent(intent)
      val power = powerStateBits()
      // Keep the main looper free: notification pacing can wait for the
      // controller, and a sticky broadcast is delivered at registration time.
      val executor = batteryExecutor ?: return
      try {
        executor.execute { applyBatteryUpdate(level, power) }
      } catch (_: Throwable) {
      }
    }
  }

  private val gattCallback = object : BluetoothGattServerCallback() {
    override fun onServiceAdded(status: Int, service: BluetoothGattService) {
      serviceAddedStatuses[service.uuid] = status
      serviceAddedLatches.remove(service.uuid)?.countDown()
      Log.i("TapDuckyBle", "Service added ${service.uuid} status=$status")
      if (status != BluetoothGatt.GATT_SUCCESS) {
        log.logError("ble", "Could not add GATT service ${service.uuid}: status $status")
      }
    }

    override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
      if (newState == BluetoothProfile.STATE_CONNECTED) {
        // The database is still being registered. A connected host would
        // stall onServiceAdded behind the Service Changed indication and can
        // keep the stack busy for ~30 s. Reject the link; the host reconnects
        // after advertising starts with the complete database.
        val rejectDuringRegistration = synchronized(lock) { registering }
        if (rejectDuringRegistration) {
          val current = synchronized(lock) { server }
          log.log("ble", "Deferring host connection during registration: ${device.address}")
          try {
            current?.cancelConnection(device)
          } catch (_: Throwable) {
          }
          return
        }
        synchronized(lock) {
          if (connected.isEmpty()) resetHostFingerprintLocked(device)
          val kinds = connected.getOrPut(device) { mutableSetOf() }
          // A bonded HID host normally reuses its CCCD configuration and does
          // not rewrite the descriptors after an app restart. Trust that
          // subscription so the session is usable; a rejected notification is
          // reported by the send path.
          if (device.bondState == BluetoothDevice.BOND_BONDED) {
            kinds.add(ReportKind.KEYBOARD)
            kinds.add(ReportKind.MOUSE)
            kinds.add(ReportKind.CONSUMER)
            // The host already completed its GATT setup in the earlier bond;
            // treat that as the write half of the OS fingerprint so the link
            // parameters alone can decide after the settle window.
            hostWriteSeen = true
            lastHostWriteAt = SystemClock.elapsedRealtime()
            log.log("ble", "Bonded host reports assumed enabled")
            Log.i("TapDuckyBle", "Bonded host reports assumed enabled: ${device.address}")
          }
          advertising = false
        }
        try {
          advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: Throwable) {
        }
        log.log(
          "ble",
          "Host connected: ${device.address} bond=${bondStateName(device.bondState)}",
        )
        listener.onBleStateChanged()
      } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
        val empty = synchronized(lock) {
          connected.remove(device)
          val noneLeft = connected.isEmpty()
          if (noneLeft) clearHostFingerprintLocked()
          noneLeft
        }
        log.log("ble", "Host disconnected: ${device.address} status=$status")
        listener.onBleStateChanged()
        if (empty && !attackModePaused && !sessionSuspended) {
          main.postDelayed({ resumeAdvertisingAsync() }, 250)
        }
      }
    }

    override fun onCharacteristicReadRequest(
      device: BluetoothDevice,
      requestId: Int,
      offset: Int,
      characteristic: BluetoothGattCharacteristic,
    ) {
      Log.i("TapDuckyBle", "Host read ${characteristic.uuid} from ${device.address}")
      val value = readableCharacteristicValue(characteristic)
      if (value == null) {
        respond(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
        return
      }
      respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
    }

    override fun onCharacteristicWriteRequest(
      device: BluetoothDevice,
      requestId: Int,
      characteristic: BluetoothGattCharacteristic,
      preparedWrite: Boolean,
      responseNeeded: Boolean,
      offset: Int,
      value: ByteArray,
    ) {
      if (preparedWrite || offset != 0) {
        respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED)
        return
      }
      noteHostWrite()
      when (characteristic.uuid) {
        BleHidSpec.PROTOCOL_MODE_CHARACTERISTIC -> {
          val mode = value.firstOrNull()?.toInt() ?: -1
          if (mode == 0 || mode == 1) {
            protocolMode = mode
            log.log("ble", "Host selected ${if (mode == 0) "boot" else "report"} protocol")
            listener.onBleStateChanged()
            respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_SUCCESS)
          } else {
            respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_FAILURE)
          }
        }
        BleHidSpec.CONTROL_POINT_CHARACTERISTIC -> {
          log.log("ble", "Control point: ${value.firstOrNull()?.toInt() ?: -1}")
          respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_SUCCESS)
        }
        BleHidSpec.BOOT_KEYBOARD_OUTPUT_CHARACTERISTIC -> {
          handleLedReport(value)
          respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_SUCCESS)
        }
        BleHidSpec.REPORT_CHARACTERISTIC -> {
          // The keyboard LED output report (ID 1, type output) is the only
          // writable Report characteristic we expose.
          if (characteristic === keyboardOutputCharacteristic) {
            handleLedReport(value)
            characteristic.value = byteArrayOf(lastLedBits.toByte())
            respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_SUCCESS)
          } else {
            respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_WRITE_NOT_PERMITTED)
          }
        }
        else -> respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_WRITE_NOT_PERMITTED)
      }
    }

    override fun onDescriptorReadRequest(
      device: BluetoothDevice,
      requestId: Int,
      offset: Int,
      descriptor: BluetoothGattDescriptor,
    ) {
      val value = when (descriptor.uuid) {
        BleHidSpec.REPORT_REFERENCE_DESCRIPTOR -> synchronized(lock) {
          reportReferences[descriptor]
        }
        BleHidSpec.CLIENT_CONFIGURATION_DESCRIPTOR -> {
          val enabled = synchronized(lock) {
            val slot = descriptors[descriptor]
            slot != null && connected[device]?.contains(slot.kind) == true
          }
          byteArrayOf(if (enabled) 0x01 else 0x00, 0x00)
        }
        else -> null
      }
      if (value == null) {
        respond(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
      } else {
        respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
      }
    }

    override fun onDescriptorWriteRequest(
      device: BluetoothDevice,
      requestId: Int,
      descriptor: BluetoothGattDescriptor,
      preparedWrite: Boolean,
      responseNeeded: Boolean,
      offset: Int,
      value: ByteArray,
    ) {
      if (preparedWrite || offset != 0 || value.size != 2) {
        respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED)
        return
      }
      if (descriptor.uuid != BleHidSpec.CLIENT_CONFIGURATION_DESCRIPTOR) {
        respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_WRITE_NOT_PERMITTED)
        return
      }
      val slot = synchronized(lock) { descriptors[descriptor] }
      if (slot == null) {
        respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_WRITE_NOT_PERMITTED)
        return
      }
      noteHostWrite()
      val enabled = (value[0].toInt() and 0x01) != 0
      synchronized(lock) {
        val kinds = connected.getOrPut(device) { mutableSetOf() }
        if (enabled) kinds.add(slot.kind) else kinds.remove(slot.kind)
        // Apple hosts subscribe to the Battery Power State CCCD after the
        // same battery/HID writes every other measured host performs.
        if (enabled && slot.kind == ReportKind.BATTERY_POWER_STATE) {
          applePowerStateSubscribed = true
        }
      }
      log.log(
        "ble",
        "Host ${if (enabled) "subscribed to" else "unsubscribed from"} ${slot.kind.name.lowercase(Locale.US)} reports",
      )
      Log.i(
        "TapDuckyBle",
        "CCCD ${if (enabled) "on" else "off"} ${slot.kind.name} from ${device.address}",
      )
      respondIfNeeded(device, requestId, responseNeeded, BluetoothGatt.GATT_SUCCESS)
      listener.onBleStateChanged()
    }

    override fun onNotificationSent(device: BluetoothDevice, status: Int) {
      synchronized(notificationLock) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
          Log.w("TapDuckyBle", "Notification failed for ${device.address}: status=$status")
          notificationFailures++
        }
        if (notificationsPending > 0) notificationsPending--
        notificationLock.notifyAll()
      }
    }

    override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
      log.log("ble", "MTU ${device.address}: $mtu")
    }

    // BluetoothGattServerCallback.onConnectionUpdated is a framework hook that
    // is hidden from compileSdk 36 (it becomes public in API 37.2). Declaring
    // it without `override` emits a normal virtual method with the same JVM
    // signature, so the framework's virtual dispatch reaches it. Do not call
    // it through reflection: hidden-API enforcement would reject that.
    @Suppress("VIRTUAL_MEMBER_HIDDEN", "UNUSED_PARAMETER")
    fun onConnectionUpdated(
      device: BluetoothDevice,
      interval: Int,
      latency: Int,
      supervisionTimeout: Int,
      status: Int,
    ) {
      synchronized(lock) {
        if (linkUpdates.size >= MAX_LINK_UPDATES) linkUpdates.removeAt(0)
        linkUpdates.add(
          BleHostOsClassifier.LinkUpdate(interval, latency, supervisionTimeout, status),
        )
      }
      val message = "Link update ${device.address}: interval=${interval * 1.25}ms " +
        "latency=$latency timeout=${supervisionTimeout * 10}ms status=$status"
      log.log("ble", message)
      Log.i("TapDuckyBle", message)
      listener.onBleStateChanged()
    }
  }

  private val advertiseCallback = object : AdvertiseCallback() {
    override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
      advertising = true
      advertiseFailure = -1
      log.log("ble", "Advertising started as $sessionDeviceName")
      advertiseLatch?.countDown()
      // Do not run the status refresh synchronously: start() still holds this
      // server's lock and the listener can block on it.
      main.post { listener.onBleStateChanged() }
    }

    override fun onStartFailure(errorCode: Int) {
      advertising = false
      advertiseFailure = errorCode
      log.logError("ble", "Advertising failed: ${advertiseErrorText(errorCode)} ($errorCode)")
      advertiseLatch?.countDown()
      main.post { listener.onBleStateChanged() }
    }
  }

  fun start(advertisedName: String? = null): StartResult = synchronized(startLock) {
    synchronized(lock) {
      if (!stopped) return StartResult(true, "already running")
      // Reject host connections until the complete database is registered.
      // A connected host makes the stack hold each onServiceAdded behind the
      // Service Changed indication and can delay delivery by ~30 s.
      registering = true
    }
    sessionDeviceName = BleHidSpec.normalizeDeviceName(advertisedName)
    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    val localAdapter = manager?.adapter
    if (localAdapter == null) {
      synchronized(lock) { registering = false }
      return StartResult(false, "Bluetooth is not available")
    }
    adapter = localAdapter
    if (!hasPermissions(context)) {
      synchronized(lock) { registering = false }
      return StartResult(false, "Bluetooth permissions are not granted")
    }
    if (!localAdapter.isEnabled) {
      synchronized(lock) { registering = false }
      return StartResult(false, "Bluetooth is turned off")
    }
    if (!localAdapter.isMultipleAdvertisementSupported) {
      synchronized(lock) { registering = false }
      return StartResult(false, "This device does not support Bluetooth LE advertising")
    }

    // Build the complete database before the GATT server is reachable. The
    // builders populate the slot/descriptor maps, so no callback can observe
    // a partially built table.
    val deviceInfo: BluetoothGattService
    val batteryService: BluetoothGattService
    val legacyMarker: BluetoothGattService
    val hidService: BluetoothGattService
    synchronized(lock) {
      deviceInfo = buildDeviceInformationService()
      lastBatteryLevel = batteryPercent()
      lastPowerState = powerStateBits()
      batteryService = buildBatteryService()
      legacyMarker = buildSessionMarkerService()
      hidService = buildHidService()
    }

    // Capture links that existed before this GATT server opened. A host that
    // connects after this point is rejected until registration completes.
    val inheritedHosts = connectedGattHosts(manager)
    val gatt = manager.openGattServer(context, gattCallback)
    if (gatt == null) {
      synchronized(lock) { registering = false }
      return StartResult(false, "Could not open the GATT server")
    }
    synchronized(lock) {
      server = gatt
      for (device in inheritedHosts) connected.remove(device)
    }
    // Apply the chosen name before advertising. Renaming an adapter with a
    // live link can briefly reconnect the host, which the fixed GATT layout
    // already accounts for.
    setDeviceName(localAdapter)
    dropInheritedHosts(gatt, inheritedHosts)

    // Android does not persist GATT server CCCD state, and Windows caches the
    // HID service handles. Varying the service order or handle layout across
    // app restarts invalidates that cache and leaves Windows writing to
    // handles this server does not own. Keep the database byte-identical on
    // every start instead; the fixed marker preserves the host's known layout.
    //
    // Do not hold the server lock during registration: the GATT callbacks and
    // onServiceAdded are delivered on the same binder thread, and a connection
    // callback blocked on this lock would stall the service-added callback.
    if (!addServiceAndWait(gatt, deviceInfo)) {
      return failStart(gatt, localAdapter, "Could not add the Device Information service")
    }
    if (!addServiceAndWait(gatt, batteryService)) {
      return failStart(gatt, localAdapter, "Could not add the Battery GATT service")
    }
    if (!addServiceAndWait(gatt, legacyMarker)) {
      return failStart(gatt, localAdapter, "Could not add the Bluetooth LE marker service")
    }
    if (!addServiceAndWait(gatt, hidService)) {
      return failStart(gatt, localAdapter, "Could not add the HID GATT service")
    }
    if (!verifyGattRegistration(gatt)) {
      return failStart(
        gatt,
        localAdapter,
        "Bluetooth LE GATT registration did not complete; try again",
      )
    }
    val leAdvertiser = localAdapter.bluetoothLeAdvertiser
    if (leAdvertiser == null) {
      return failStart(gatt, localAdapter, "Bluetooth LE advertising is not available")
    }
    synchronized(lock) {
      advertiser = leAdvertiser
      stopped = false
      attackModePaused = false
      sessionSuspended = false
      registering = false
    }
    log.log(
      "ble",
      "HID service 0x1812 ready: ${slots.size} input report slots, " +
        "report map ${BleHidSpec.REPORT_MAP.size} bytes",
    )
    if (!startAdvertisingAndWait(leAdvertiser, localAdapter)) {
      val message = "Could not start advertising: ${advertiseErrorText(advertiseFailure)}"
      stop()
      return StartResult(false, message)
    }
    synchronized(lock) {
      batteryExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "tapducky-battery")
      }
    }
    registerReceivers()
    log.log("ble", "HID GATT server ready")
    StartResult(true, "Advertising as $sessionDeviceName")
  }

  private fun failStart(
    gatt: BluetoothGattServer,
    localAdapter: BluetoothAdapter,
    message: String,
  ): StartResult {
    log.logError("ble", message)
    cleanupFailedStart(gatt, localAdapter)
    return StartResult(false, message)
  }

  fun stop() {
    synchronized(lock) {
      if (stopped && server == null) return
      stopped = true
      registering = false
      advertising = false
      attackModePaused = false
      sessionSuspended = false
      batteryExecutor?.shutdownNow()
      batteryExecutor = null
      try {
        advertiser?.stopAdvertising(advertiseCallback)
      } catch (_: Throwable) {
      }
      advertiser = null
      val current = server
      server = null
      val devices = connected.keys.toList()
      connected.clear()
      for (device in devices) {
        try {
          current?.cancelConnection(device)
        } catch (_: Throwable) {
        }
      }
      try {
        current?.clearServices()
      } catch (_: Throwable) {
      }
      try {
        current?.close()
      } catch (_: Throwable) {
      }
      restoreDeviceName()
      if (receiverRegistered) {
        try {
          context.unregisterReceiver(stateReceiver)
        } catch (_: Throwable) {
        }
        try {
          context.unregisterReceiver(batteryReceiver)
        } catch (_: Throwable) {
        }
        receiverRegistered = false
      }
      clearSlots()
      log.log("ble", "HID GATT server stopped")
    }
    main.post { listener.onBleStateChanged() }
  }

  /** Stop advertising and drop the connected host (ATTACKMODE OFF). */
  fun pauseForAttackModeOff(): Boolean {
    val devices = synchronized(lock) {
      attackModePaused = true
      advertising = false
      val list = connected.keys.toList()
      connected.clear()
      list
    }
    try {
      advertiser?.stopAdvertising(advertiseCallback)
    } catch (_: Throwable) {
    }
    val current = server
    for (device in devices) {
      try {
        current?.cancelConnection(device)
      } catch (_: Throwable) {
      }
    }
    log.log("ble", "Advertising stopped and host disconnected")
    listener.onBleStateChanged()
    return true
  }

  /** Restart connectable advertising after ATTACKMODE HID. */
  fun resumeAdvertising(): Boolean {
    synchronized(lock) {
      attackModePaused = false
      if (stopped) return false
      if (advertising) return true
      if (connected.isNotEmpty()) return true
    }
    return startAdvertisingAndWait(advertiser ?: return false, adapter ?: return false)
  }

  private fun resumeAdvertisingAsync() {
    synchronized(lock) {
      if (stopped || attackModePaused || sessionSuspended || advertising ||
        connected.isNotEmpty()
      ) {
        return
      }
    }
    val leAdvertiser = advertiser ?: return
    adapter?.let(::setDeviceName)
    try {
      advertiseFailure = -1
      leAdvertiser.startAdvertising(
        advertiseSettings(),
        advertiseData(),
        scanResponseData(),
        advertiseCallback,
      )
    } catch (t: Throwable) {
      log.logError("ble", "Could not resume advertising: ${t.message}")
    }
  }

  fun isConnected(): Boolean = synchronized(lock) { connected.isNotEmpty() }

  fun isAdvertising(): Boolean = advertising

  /**
   * True while advertising is active or expected: after a host disconnects
   * the server waits 250 ms before restarting the advertiser, and the status
   * must not flicker to "idle" during that gap. A real advertiser failure is
   * excluded so the error can be shown instead.
   */
  fun isAdvertisingOrPending(): Boolean = synchronized(lock) {
    advertising || (
      !stopped && !attackModePaused && !sessionSuspended &&
        connected.isEmpty() && advertiseFailure == -1
      )
  }

  fun advertisingErrorMessage(): String? =
    if (advertiseFailure != -1) advertiseErrorText(advertiseFailure) else null

  fun isRunning(): Boolean = synchronized(lock) { !stopped && server != null }

  /**
   * Stop advertising but keep the GATT server and the bonded host's CCCD
   * state. Re-arming the same app process resumes this server, so Windows'
   * cached notification subscription stays valid instead of being lost with
   * a newly created GATT database.
   */
  fun suspendSession() {
    synchronized(lock) {
      sessionSuspended = true
      advertising = false
      try {
        advertiser?.stopAdvertising(advertiseCallback)
      } catch (_: Throwable) {
      }
    }
    log.log("ble", "Bluetooth LE session suspended; host subscription kept")
    listener.onBleStateChanged()
  }

  /** Resume a suspended session; an already connected bonded host is kept. */
  fun resumeSession(advertisedName: String? = null): StartResult {
    synchronized(lock) {
      if (stopped || server == null) {
        return StartResult(false, "Bluetooth LE session is not running")
      }
      if (advertisedName != null) {
        val name = BleHidSpec.normalizeDeviceName(advertisedName)
        if (name != sessionDeviceName) {
          sessionDeviceName = name
          if (connected.isEmpty()) adapter?.let { setDeviceName(it) }
        }
      }
      sessionSuspended = false
      attackModePaused = false
      if (connected.isNotEmpty()) {
        advertising = false
        log.log("ble", "Bluetooth LE resumed with the existing host")
        return StartResult(true, "Bluetooth LE host connected")
      }
      val localAdapter = adapter ?: return StartResult(false, "Bluetooth is not available")
      val leAdvertiser = advertiser ?: localAdapter.bluetoothLeAdvertiser
        ?: return StartResult(false, "Bluetooth LE advertising is not available")
      advertiser = leAdvertiser
      if (!startAdvertisingAndWait(leAdvertiser, localAdapter)) {
        return StartResult(
          false,
          "Could not start advertising: ${advertiseErrorText(advertiseFailure)}",
        )
      }
      log.log("ble", "Bluetooth LE session resumed")
      return StartResult(true, "Advertising as $sessionDeviceName")
    }
  }

  /** Apply a new advertised name to the running session. */
  fun setAdvertisedName(raw: String?) {
    val name = BleHidSpec.normalizeDeviceName(raw)
    var restartAdvertising = false
    synchronized(lock) {
      if (name == sessionDeviceName) return
      sessionDeviceName = name
      if (stopped) return
      val localAdapter = adapter ?: return
      // A user-initiated rename updates the adapter even while a host is
      // connected; the advertising restart below only runs when idle.
      setDeviceName(localAdapter)
      if (connected.isEmpty() && advertising && !attackModePaused && !sessionSuspended) {
        try {
          advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: Throwable) {
        }
        advertising = false
        restartAdvertising = true
      }
    }
    if (restartAdvertising) {
      log.log("ble", "Advertised name changed; restarting advertising")
      main.postDelayed({ resumeAdvertisingAsync() }, 250)
    }
    listener.onBleStateChanged()
  }

  fun isBonded(): Boolean = synchronized(lock) {
    connected.keys.any { it.bondState == BluetoothDevice.BOND_BONDED }
  }

  fun connectedSummary(): String? = synchronized(lock) {
    connected.keys.firstOrNull()?.let { device ->
      "${device.name ?: "unknown"} (${device.address})"
    }
  }

  fun isReportReady(kind: ReportKind): Boolean = synchronized(lock) {
    connected.values.any { kind in it }
  }

  fun isKeyboardReady(): Boolean =
    isReportReady(ReportKind.KEYBOARD) || isReportReady(ReportKind.BOOT_KEYBOARD)

  /** Wait until [kind] has a subscribed host; returns false on timeout. */
  fun waitForReportReady(kind: ReportKind, timeoutMs: Long): Boolean {
    val start = SystemClock.elapsedRealtime()
    while (SystemClock.elapsedRealtime() - start < timeoutMs) {
      if (isReportReady(kind) || (kind == ReportKind.KEYBOARD && isReportReady(ReportKind.BOOT_KEYBOARD))) {
        return true
      }
      try {
        Thread.sleep(30)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return false
      }
    }
    return isReportReady(kind) || (kind == ReportKind.KEYBOARD && isReportReady(ReportKind.BOOT_KEYBOARD))
  }

  /**
   * Best-effort host OS guess from the measured HOGP client fingerprint. The
   * rules mirror the Flipper HID profile classifier: an Apple host subscribes
   * to the Battery Power State CCCD, and the remaining hosts differ in the
   * supervision timeout they negotiate. Returns null until decisive.
   */
  fun inferredHostOsName(): String? {
    val hostOs = hostOsGuess() ?: return null
    if (hostOs != lastReportedOs) {
      lastReportedOs = hostOs
      log.log("ble", "Host OS detected: ${hostOs.name}")
      Log.i("TapDuckyBle", "Host OS detected: ${hostOs.name}")
    }
    return hostOs.name
  }

  /** True while the fingerprint can still become decisive for this host. */
  fun isHostOsDetecting(): Boolean {
    if (!isConnected()) return false
    if (hostOsGuess() != null) return false
    return SystemClock.elapsedRealtime() - connectedAt < BleHostOsClassifier.WINDOW_MS
  }

  fun sendKeyboard(modifiers: Int, keys: List<Int>): Boolean =
    sendKeyboardReport(BleHidSpec.keyboardPayload(modifiers, keys))

  fun sendKeyboardReport(report: ByteArray): Boolean {
    val boot = protocolMode == 0
    return send(if (boot) ReportKind.BOOT_KEYBOARD else ReportKind.KEYBOARD, report)
  }

  fun sendConsumer(usage: Int): Boolean =
    send(ReportKind.CONSUMER, BleHidSpec.consumerPayload(usage))

  fun sendMouse(buttons: Int, dx: Int, dy: Int, wheel: Int): Boolean =
    send(ReportKind.MOUSE, BleHidSpec.mousePayload(buttons, dx, dy, wheel))

  fun ledBits(): Int = lastLedBits

  private fun send(kind: ReportKind, value: ByteArray): Boolean {
    val targets: List<BluetoothDevice>
    val characteristic: BluetoothGattCharacteristic
    synchronized(lock) {
      if (stopped || server == null) return false
      val slot = slots.firstOrNull { it.kind == kind } ?: return false
      targets = connected.filterValues { kind in it }.keys.toList()
      if (targets.isEmpty()) return false
      characteristic = slot.characteristic
      characteristic.value = value
      when (kind) {
        ReportKind.KEYBOARD -> lastKeyboard = value
        ReportKind.BOOT_KEYBOARD -> lastBootKeyboard = value
        ReportKind.CONSUMER -> lastConsumer = value
        ReportKind.MOUSE -> lastMouse = value
        ReportKind.BATTERY_LEVEL ->
          lastBatteryLevel = value.firstOrNull()?.toInt()?.and(0xFF) ?: lastBatteryLevel
        ReportKind.BATTERY_POWER_STATE ->
          lastPowerState = value.firstOrNull()?.toInt()?.and(0xFF) ?: lastPowerState
      }
    }
    return notifyDevices(characteristic, targets, value)
  }

  private fun notifyDevices(
    characteristic: BluetoothGattCharacteristic,
    targets: List<BluetoothDevice>,
    value: ByteArray,
  ): Boolean {
    synchronized(notificationLock) {
      notificationsPending = targets.size
      notificationFailures = 0
    }
    var sent = 0
    for (device in targets) {
      val ok = try {
        val current = server
        if (current == null) {
          false
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          val code = current.notifyCharacteristicChanged(device, characteristic, false, value)
          if (code != BluetoothStatusCodes.SUCCESS) {
            Log.w(
              "TapDuckyBle",
              "notifyCharacteristicChanged code=$code uuid=${characteristic.uuid} " +
                "handle=${characteristic.instanceId} device=${device.address}",
            )
          }
          code == BluetoothStatusCodes.SUCCESS
        } else {
          @Suppress("DEPRECATION")
          characteristic.value = value
          @Suppress("DEPRECATION")
          current.notifyCharacteristicChanged(device, characteristic, false)
        }
      } catch (_: Throwable) {
        false
      }
      if (ok) {
        sent++
      } else {
        Log.w("TapDuckyBle", "Notification to ${device.address} was rejected")
        synchronized(notificationLock) {
          if (notificationsPending > 0) notificationsPending--
          notificationLock.notifyAll()
        }
      }
    }
    if (sent == 0) return false
    var failures = 0
    synchronized(notificationLock) {
      val deadline = SystemClock.elapsedRealtime() + NOTIFY_TIMEOUT_MS
      while (notificationsPending > 0) {
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0) break
        try {
          notificationLock.wait(remaining)
        } catch (_: InterruptedException) {
          Thread.currentThread().interrupt()
          break
        }
      }
      notificationsPending = 0
      failures = notificationFailures
      notificationFailures = 0
    }
    return sent > 0 && failures == 0
  }

  private fun handleLedReport(value: ByteArray) {
    // HOGP report values exclude the report ID, but tolerate a host that
    // prefixes it so the LED reflection path keeps working.
    val bits = if (value.size >= 2 &&
      (value[0].toInt() and 0xFF) == BleHidSpec.REPORT_ID_KEYBOARD
    ) {
      value[1].toInt() and 0x1F
    } else {
      BleHidSpec.ledBits(value) ?: return
    }
    lastLedBits = bits
    listener.onBleLedReport(bits)
  }

  private fun hostOsGuess(): BleHostOs? = synchronized(lock) {
    val address = connected.keys.firstOrNull()?.address
    val currentMax = linkUpdates
      .filter { it.status == 0 }
      .maxOfOrNull { it.timeout } ?: 0
    val storedMax = if (address == null) 0 else {
      hostOsPreferences.getInt("$address:max_timeout", 0)
    }
    if (address != null && currentMax > storedMax) {
      hostOsPreferences.edit().putInt("$address:max_timeout", currentMax).apply()
    }
    val guess = BleHostOsClassifier.classify(
      BleHostOsClassifier.Fingerprint(
        connected = connected.isNotEmpty(),
        addressType = linkAddressType,
        updates = linkUpdates.toList(),
        writesSeen = hostWriteSeen,
        sinceLastWriteMs = if (lastHostWriteAt == 0L) {
          Long.MAX_VALUE
        } else {
          SystemClock.elapsedRealtime() - lastHostWriteAt
        },
        applePowerStateSubscribed = applePowerStateSubscribed,
        historicalMaxTimeout = storedMax,
      ),
    )
    if (guess != null) {
      val cached = cachedHostOs(address)
      // A short supervision timeout can make Windows look like ChromeOS or
      // Linux on a later reconnect. Keep a previously decisive desktop host
      // label unless the new observation is itself decisive.
      if (cached != null && isLowConfidenceOs(guess) && !isLowConfidenceOs(cached)) {
        return cached
      }
      cacheHostOs(address, guess)
      return guess
    }
    // An app restart can reattach to the host's existing LE link without a
    // fresh connection update. Reuse the last result for that host so the
    // dashboard does not regress to Unknown; a new decisive fingerprint
    // overwrites it.
    return cachedHostOs(address)
  }

  private fun isLowConfidenceOs(os: BleHostOs): Boolean =
    os == BleHostOs.CHROMEOS || os == BleHostOs.LINUX

  private fun cachedHostOs(address: String?): BleHostOs? {
    if (address == null) return null
    val name = hostOsPreferences.getString(address, null) ?: return null
    return BleHostOs.values().firstOrNull { it.name == name }
  }

  private fun cacheHostOs(address: String?, os: BleHostOs) {
    if (address == null) return
    hostOsPreferences.edit().putString(address, os.name).apply()
  }

  private fun resetHostFingerprintLocked(device: BluetoothDevice) {
    linkUpdates.clear()
    hostWriteSeen = false
    lastHostWriteAt = 0L
    applePowerStateSubscribed = false
    lastReportedOs = null
    connectedAt = SystemClock.elapsedRealtime()
    // BluetoothDevice.getAddressType() is API 35+. The classifier only uses
    // it for the Apple/iOS split when no connection update was accepted; an
    // older platform falls back to the update/latency signals.
    linkAddressType = if (Build.VERSION.SDK_INT >= 35) {
      try {
        device.addressType
      } catch (_: Throwable) {
        BluetoothDevice.ADDRESS_TYPE_UNKNOWN
      }
    } else {
      BluetoothDevice.ADDRESS_TYPE_UNKNOWN
    }
  }

  private fun clearHostFingerprintLocked() {
    linkUpdates.clear()
    hostWriteSeen = false
    lastHostWriteAt = 0L
    applePowerStateSubscribed = false
    lastReportedOs = null
    connectedAt = 0L
    linkAddressType = BluetoothDevice.ADDRESS_TYPE_UNKNOWN
  }

  private fun noteHostWrite() {
    synchronized(lock) {
      hostWriteSeen = true
      lastHostWriteAt = SystemClock.elapsedRealtime()
    }
  }

  private fun applyBatteryUpdate(level: Int, power: Int) {
    var changed = false
    synchronized(lock) {
      if (level != lastBatteryLevel) {
        lastBatteryLevel = level
        changed = true
      }
      if (power != lastPowerState) {
        lastPowerState = power
        changed = true
      }
    }
    if (!changed) return
    val levelCharacteristic = batteryLevelCharacteristic ?: return
    val powerCharacteristic = batteryPowerStateCharacteristic ?: return
    notifyBattery(levelCharacteristic, level, powerCharacteristic, power)
  }

  private fun notifyBattery(
    levelCharacteristic: BluetoothGattCharacteristic,
    level: Int,
    powerCharacteristic: BluetoothGattCharacteristic,
    power: Int,
  ) {
    val levelBytes = byteArrayOf(level.toByte())
    val powerBytes = byteArrayOf(power.toByte())
    val levelTargets: List<BluetoothDevice>
    val powerTargets: List<BluetoothDevice>
    synchronized(lock) {
      if (stopped) return
      levelTargets = connected.filterValues { ReportKind.BATTERY_LEVEL in it }.keys.toList()
      powerTargets = connected.filterValues { ReportKind.BATTERY_POWER_STATE in it }.keys.toList()
    }
    if (levelTargets.isNotEmpty()) {
      levelCharacteristic.value = levelBytes
      notifyDevices(levelCharacteristic, levelTargets, levelBytes)
    }
    if (powerTargets.isNotEmpty()) {
      powerCharacteristic.value = powerBytes
      notifyDevices(powerCharacteristic, powerTargets, powerBytes)
    }
  }

  private fun batteryPercent(intent: Intent? = null): Int {
    var percent = -1
    if (intent != null) {
      val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
      val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
      if (level >= 0 && scale > 0) percent = level * 100 / scale
    }
    if (percent < 0) {
      percent = (context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
    }
    return if (percent in 0..100) percent else 100
  }

  private fun powerStateBits(): Int {
    val charging = (context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
      ?.isCharging == true
    return BleHidSpec.batteryPowerStateBits(charging)
  }

  private fun readableCharacteristicValue(characteristic: BluetoothGattCharacteristic): ByteArray? {
    return when (characteristic.uuid) {
      BleHidSpec.HID_INFORMATION_CHARACTERISTIC -> BleHidSpec.HID_INFORMATION
      BleHidSpec.REPORT_MAP_CHARACTERISTIC -> BleHidSpec.REPORT_MAP
      BleHidSpec.PROTOCOL_MODE_CHARACTERISTIC -> byteArrayOf(protocolMode.toByte())
      BleHidSpec.BOOT_KEYBOARD_INPUT_CHARACTERISTIC -> lastBootKeyboard
      BleHidSpec.BOOT_KEYBOARD_OUTPUT_CHARACTERISTIC -> byteArrayOf(lastLedBits.toByte())
      BleHidSpec.MANUFACTURER_NAME_CHARACTERISTIC ->
        BleHidSpec.MANUFACTURER_NAME.toByteArray(Charsets.UTF_8)
      BleHidSpec.MODEL_NUMBER_CHARACTERISTIC ->
        BleHidSpec.MODEL_NUMBER.toByteArray(Charsets.UTF_8)
      BleHidSpec.PNP_ID_CHARACTERISTIC -> pnpIdValue()
      BleHidSpec.BATTERY_LEVEL_CHARACTERISTIC -> {
        lastBatteryLevel = batteryPercent()
        byteArrayOf(lastBatteryLevel.toByte())
      }
      BleHidSpec.BATTERY_POWER_STATE_CHARACTERISTIC -> {
        lastPowerState = powerStateBits()
        byteArrayOf(lastPowerState.toByte())
      }
      BleHidSpec.REPORT_CHARACTERISTIC -> {
        if (characteristic === keyboardOutputCharacteristic) {
          byteArrayOf(lastLedBits.toByte())
        } else {
          val slot = synchronized(lock) { slots.firstOrNull { it.characteristic === characteristic } }
          when (slot?.kind) {
            ReportKind.KEYBOARD -> lastKeyboard
            ReportKind.BOOT_KEYBOARD -> lastBootKeyboard
            ReportKind.CONSUMER -> lastConsumer
            ReportKind.MOUSE -> lastMouse
            ReportKind.BATTERY_LEVEL -> byteArrayOf(lastBatteryLevel.toByte())
            ReportKind.BATTERY_POWER_STATE -> byteArrayOf(lastPowerState.toByte())
            null -> null
          }
        }
      }
      else -> null
    }
  }

  private fun pnpIdValue(): ByteArray = byteArrayOf(
    0x02, // vendor ID source: USB Implementers Forum
    (BleHidSpec.PNP_VENDOR_ID and 0xFF).toByte(),
    ((BleHidSpec.PNP_VENDOR_ID shr 8) and 0xFF).toByte(),
    (BleHidSpec.PNP_PRODUCT_ID and 0xFF).toByte(),
    ((BleHidSpec.PNP_PRODUCT_ID shr 8) and 0xFF).toByte(),
    (BleHidSpec.PNP_VERSION and 0xFF).toByte(),
    ((BleHidSpec.PNP_VERSION shr 8) and 0xFF).toByte(),
  )

  private fun buildHidService(): BluetoothGattService {
    val service = BluetoothGattService(
      BleHidSpec.HID_SERVICE,
      BluetoothGattService.SERVICE_TYPE_PRIMARY,
    )

    val info = BluetoothGattCharacteristic(
      BleHidSpec.HID_INFORMATION_CHARACTERISTIC,
      BluetoothGattCharacteristic.PROPERTY_READ,
      BluetoothGattCharacteristic.PERMISSION_READ,
    ).apply { value = BleHidSpec.HID_INFORMATION }
    service.addCharacteristic(info)

    val reportMap = BluetoothGattCharacteristic(
      BleHidSpec.REPORT_MAP_CHARACTERISTIC,
      BluetoothGattCharacteristic.PROPERTY_READ,
      BluetoothGattCharacteristic.PERMISSION_READ,
    ).apply { value = BleHidSpec.REPORT_MAP }
    service.addCharacteristic(reportMap)

    val controlPoint = BluetoothGattCharacteristic(
      BleHidSpec.CONTROL_POINT_CHARACTERISTIC,
      BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
      BluetoothGattCharacteristic.PERMISSION_WRITE,
    )
    service.addCharacteristic(controlPoint)

    val protocol = BluetoothGattCharacteristic(
      BleHidSpec.PROTOCOL_MODE_CHARACTERISTIC,
      BluetoothGattCharacteristic.PROPERTY_READ or
        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
      BluetoothGattCharacteristic.PERMISSION_READ or
        BluetoothGattCharacteristic.PERMISSION_WRITE,
    ).apply { value = byteArrayOf(1) }
    service.addCharacteristic(protocol)

    addInputReport(
      service,
      ReportKind.KEYBOARD,
      BleHidSpec.REPORT_ID_KEYBOARD,
      initial = lastKeyboard,
    )
    keyboardOutputCharacteristic = addOutputReport(
      service,
      BleHidSpec.REPORT_ID_KEYBOARD,
      BleHidSpec.REPORT_TYPE_OUTPUT,
    )
    addInputReport(
      service,
      ReportKind.MOUSE,
      BleHidSpec.REPORT_ID_MOUSE,
      initial = lastMouse,
    )
    addInputReport(
      service,
      ReportKind.CONSUMER,
      BleHidSpec.REPORT_ID_CONSUMER,
      initial = lastConsumer,
    )

    val bootInput = BluetoothGattCharacteristic(
      BleHidSpec.BOOT_KEYBOARD_INPUT_CHARACTERISTIC,
      BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
      BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED,
    ).apply { value = lastBootKeyboard }
    addCccd(bootInput, ReportKind.BOOT_KEYBOARD, BleHidSpec.REPORT_ID_KEYBOARD)
    service.addCharacteristic(bootInput)

    val bootOutput = BluetoothGattCharacteristic(
      BleHidSpec.BOOT_KEYBOARD_OUTPUT_CHARACTERISTIC,
      BluetoothGattCharacteristic.PROPERTY_READ or
        BluetoothGattCharacteristic.PROPERTY_WRITE or
        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
      BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or
        BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED,
    ).apply { value = byteArrayOf(0) }
    service.addCharacteristic(bootOutput)
    bootKeyboardOutputCharacteristic = bootOutput
    return service
  }

  private fun addInputReport(
    service: BluetoothGattService,
    kind: ReportKind,
    reportId: Int,
    initial: ByteArray,
  ) {
    val characteristic = BluetoothGattCharacteristic(
      BleHidSpec.REPORT_CHARACTERISTIC,
      BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
      BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED,
    ).apply { value = initial }
    val reference = BluetoothGattDescriptor(
      BleHidSpec.REPORT_REFERENCE_DESCRIPTOR,
      BluetoothGattDescriptor.PERMISSION_READ,
    ).apply { value = BleHidSpec.reportReference(reportId, BleHidSpec.REPORT_TYPE_INPUT) }
    characteristic.addDescriptor(reference)
    reportReferences[reference] = BleHidSpec.reportReference(reportId, BleHidSpec.REPORT_TYPE_INPUT)
    addCccd(characteristic, kind, reportId)
    service.addCharacteristic(characteristic)
  }

  private fun addOutputReport(
    service: BluetoothGattService,
    reportId: Int,
    reportType: Int,
  ): BluetoothGattCharacteristic {
    val characteristic = BluetoothGattCharacteristic(
      BleHidSpec.REPORT_CHARACTERISTIC,
      BluetoothGattCharacteristic.PROPERTY_READ or
        BluetoothGattCharacteristic.PROPERTY_WRITE or
        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
      BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or
        BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED,
    ).apply { value = byteArrayOf(0) }
    val reference = BluetoothGattDescriptor(
      BleHidSpec.REPORT_REFERENCE_DESCRIPTOR,
      BluetoothGattDescriptor.PERMISSION_READ,
    ).apply { value = BleHidSpec.reportReference(reportId, reportType) }
    characteristic.addDescriptor(reference)
    reportReferences[reference] = BleHidSpec.reportReference(reportId, reportType)
    service.addCharacteristic(characteristic)
    return characteristic
  }

  private fun addCccd(
    characteristic: BluetoothGattCharacteristic,
    kind: ReportKind,
    reportId: Int,
  ): ReportSlot {
    val cccd = BluetoothGattDescriptor(
      BleHidSpec.CLIENT_CONFIGURATION_DESCRIPTOR,
      BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or
        BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED,
    ).apply {
      // A bonded HID host reuses its CCCD configuration without rewriting it
      // after the server restarts. Start enabled so the stack accepts the
      // notifications the host still expects; a host that explicitly
      // unsubscribes updates this through onDescriptorWriteRequest.
      value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
    }
    characteristic.addDescriptor(cccd)
    val slot = ReportSlot(kind, reportId, characteristic, cccd)
    slots.add(slot)
    descriptors[cccd] = slot
    return slot
  }

  /**
   * A fixed vendor service retained so the GATT database stays byte-stable
   * across server generations: Windows caches the HID handle map, and moving
   * the HID service breaks its cached report subscriptions. The size and
   * values must not vary between starts.
   */
  private fun buildSessionMarkerService(): BluetoothGattService {
    val service = BluetoothGattService(
      SESSION_MARKER_SERVICE,
      BluetoothGattService.SERVICE_TYPE_PRIMARY,
    )
    service.addCharacteristic(
      BluetoothGattCharacteristic(
        SESSION_MARKER_CHARACTERISTIC,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ,
      ).apply { value = byteArrayOf(0) },
    )
    return service
  }

  private fun buildDeviceInformationService(): BluetoothGattService {
    val service = BluetoothGattService(
      BleHidSpec.DEVICE_INFORMATION_SERVICE,
      BluetoothGattService.SERVICE_TYPE_PRIMARY,
    )
    service.addCharacteristic(
      BluetoothGattCharacteristic(
        BleHidSpec.MANUFACTURER_NAME_CHARACTERISTIC,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ,
      ).apply { value = BleHidSpec.MANUFACTURER_NAME.toByteArray(Charsets.UTF_8) },
    )
    service.addCharacteristic(
      BluetoothGattCharacteristic(
        BleHidSpec.MODEL_NUMBER_CHARACTERISTIC,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ,
      ).apply { value = BleHidSpec.MODEL_NUMBER.toByteArray(Charsets.UTF_8) },
    )
    service.addCharacteristic(
      BluetoothGattCharacteristic(
        BleHidSpec.PNP_ID_CHARACTERISTIC,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ,
      ).apply { value = pnpIdValue() },
    )
    return service
  }

  /**
   * HOGP makes the Battery Service mandatory. The Battery Power State CCCD is
   * also the measured Apple-host discriminator used by the OS classifier.
   */
  private fun buildBatteryService(): BluetoothGattService {
    val service = BluetoothGattService(
      BleHidSpec.BATTERY_SERVICE,
      BluetoothGattService.SERVICE_TYPE_PRIMARY,
    )
    val level = BluetoothGattCharacteristic(
      BleHidSpec.BATTERY_LEVEL_CHARACTERISTIC,
      BluetoothGattCharacteristic.PROPERTY_READ or
        BluetoothGattCharacteristic.PROPERTY_NOTIFY,
      BluetoothGattCharacteristic.PERMISSION_READ,
    ).apply { value = byteArrayOf(lastBatteryLevel.toByte()) }
    addCccd(level, ReportKind.BATTERY_LEVEL, 0)
    service.addCharacteristic(level)
    batteryLevelCharacteristic = level

    val powerState = BluetoothGattCharacteristic(
      BleHidSpec.BATTERY_POWER_STATE_CHARACTERISTIC,
      BluetoothGattCharacteristic.PROPERTY_READ or
        BluetoothGattCharacteristic.PROPERTY_NOTIFY,
      BluetoothGattCharacteristic.PERMISSION_READ,
    ).apply { value = byteArrayOf(lastPowerState.toByte()) }
    addCccd(powerState, ReportKind.BATTERY_POWER_STATE, 0)
    service.addCharacteristic(powerState)
    batteryPowerStateCharacteristic = powerState
    return service
  }

  /**
   * A fresh GATT server inherits an LE link that survived the previous app
   * process. Adding services then waits for the host's Service Changed
   * acknowledgement (8 s was observed) and the arm stalls. Drop the stale
   * link; the host reconnects to the new advertisement with a fresh
   * fingerprint.
   */
  private fun connectedGattHosts(manager: BluetoothManager): List<BluetoothDevice> =
    try {
      manager.getConnectedDevices(BluetoothProfile.GATT_SERVER)
    } catch (_: Throwable) {
      emptyList()
    }

  private fun dropInheritedHosts(
    gatt: BluetoothGattServer,
    devices: List<BluetoothDevice>,
  ) {
    if (devices.isEmpty()) return
    for (device in devices) {
      synchronized(lock) { connected.remove(device) }
      log.log("ble", "Dropping inherited host ${device.address}")
      try {
        gatt.cancelConnection(device)
      } catch (_: Throwable) {
      }
    }
  }

  private fun addServiceAndWait(gatt: BluetoothGattServer, service: BluetoothGattService): Boolean {
    val latch = CountDownLatch(1)
    // Key the wait by service UUID: a delayed callback from an earlier
    // service must not complete the wait for a different service.
    serviceAddedLatches[service.uuid] = latch
    serviceAddedStatuses.remove(service.uuid)
    if (!gatt.addService(service)) {
      serviceAddedLatches.remove(service.uuid)
      return false
    }
    // BluetoothGattServer holds one mPendingService. Adding the next service
    // before onServiceAdded arrives makes the framework drop this service's
    // handle map: its characteristics keep instanceId 0, so notifications fail
    // with GATT_ILLEGAL_PARAMETER (status 135) and incoming reads are rejected
    // as "No char for handle". Wait for this service before adding the next.
    val completed = latch.await(SERVICE_ADD_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    serviceAddedLatches.remove(service.uuid)
    if (!completed) {
      log.logError(
        "ble",
        "Service ${service.uuid} registration timed out after ${SERVICE_ADD_TIMEOUT_MS}ms",
      )
      return false
    }
    return serviceAddedStatuses.remove(service.uuid) == BluetoothGatt.GATT_SUCCESS
  }

  /**
   * The app's characteristic/descriptor objects are usable only after the
   * framework copies the native handles into them in onServiceAdded. A zero
   * instanceId means the handle map was lost (for example because another
   * service was added while this one was pending), which makes notifications
   * fail with status 135 and incoming reads fail with "No char for handle".
   * Refuse to arm on an incomplete registration instead of failing later
   * during a payload.
   */
  private fun verifyGattRegistration(gatt: BluetoothGattServer): Boolean {
    val hid = gatt.getService(BleHidSpec.HID_SERVICE)
    if (hid == null) {
      log.logError("ble", "HID service missing from the registered GATT database")
      return false
    }
    val snapshot = synchronized(lock) { slots.toList() }
    val invalid = snapshot.filter { it.characteristic.instanceId == 0 }
    val bootOutput = bootKeyboardOutputCharacteristic
    if (invalid.isNotEmpty() || (bootOutput != null && bootOutput.instanceId == 0)) {
      val bootNote = if (bootOutput?.instanceId == 0) ",BOOT_KEYBOARD_OUTPUT=0" else ""
      log.logError(
        "ble",
        "GATT registration incomplete: " +
          invalid.joinToString(",") { "${it.kind}=0" } + bootNote,
      )
      return false
    }
    Log.i(
      "TapDuckyBle",
      "GATT registration verified: HID chars=${hid.characteristics.size}, " +
        snapshot.joinToString(",") { "${it.kind}:${it.characteristic.instanceId}" },
    )
    return true
  }

  private fun startAdvertisingAndWait(
    leAdvertiser: BluetoothLeAdvertiser,
    localAdapter: BluetoothAdapter,
  ): Boolean {
    if (!localAdapter.isEnabled) return false
    setDeviceName(localAdapter)
    val latch = CountDownLatch(1)
    advertiseLatch = latch
    advertiseFailure = -1
    return try {
      leAdvertiser.startAdvertising(
        advertiseSettings(),
        advertiseData(),
        scanResponseData(),
        advertiseCallback,
      )
      val done = latch.await(5, TimeUnit.SECONDS)
      advertiseLatch = null
      done && advertiseFailure == -1 && advertising
    } catch (t: Throwable) {
      advertiseLatch = null
      log.logError("ble", "Advertising could not start: ${t.message}")
      false
    }
  }

  private fun advertiseSettings(): AdvertiseSettings = AdvertiseSettings.Builder()
    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
    .setConnectable(true)
    .setTimeout(0)
    .build()

  private fun advertiseData(): AdvertiseData = AdvertiseData.Builder()
    .addServiceUuid(ParcelUuid(BleHidSpec.HID_SERVICE))
    .build()

  private fun scanResponseData(): AdvertiseData = AdvertiseData.Builder()
    .setIncludeDeviceName(true)
    .build()

  private fun setDeviceName(localAdapter: BluetoothAdapter) {
    try {
      val desired = sessionDeviceName
      val previous = localAdapter.name
      if (previous.isNullOrBlank() || previous == desired) return
      if (localAdapter.setName(desired)) {
        if (adapterNameBefore == null) adapterNameBefore = previous
        adapterNameChanged = true
      }
    } catch (_: Throwable) {
    }
  }

  private fun restoreDeviceName() {
    if (!adapterNameChanged) return
    val previous = adapterNameBefore
    val localAdapter = adapter
    if (previous == null || localAdapter == null) return
    try {
      localAdapter.setName(previous)
    } catch (_: Throwable) {
    }
    adapterNameChanged = false
    adapterNameBefore = null
  }

  private fun registerReceivers() {
    if (receiverRegistered) return
    val filter = IntentFilter().apply {
      addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
      addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
    }
    try {
      ContextCompat.registerReceiver(
        context,
        stateReceiver,
        filter,
        ContextCompat.RECEIVER_NOT_EXPORTED,
      )
      receiverRegistered = true
    } catch (_: Throwable) {
      return
    }
    try {
      ContextCompat.registerReceiver(
        context,
        batteryReceiver,
        IntentFilter(Intent.ACTION_BATTERY_CHANGED),
        ContextCompat.RECEIVER_NOT_EXPORTED,
      )
    } catch (_: Throwable) {
    }
  }

  private fun cleanupFailedStart(gatt: BluetoothGattServer, localAdapter: BluetoothAdapter) {
    registering = false
    batteryExecutor?.shutdownNow()
    batteryExecutor = null
    try {
      gatt.clearServices()
    } catch (_: Throwable) {
    }
    try {
      gatt.close()
    } catch (_: Throwable) {
    }
    server = null
    connected.clear()
    clearSlots()
    restoreDeviceName()
    if (receiverRegistered) {
      try {
        context.unregisterReceiver(stateReceiver)
      } catch (_: Throwable) {
      }
      try {
        context.unregisterReceiver(batteryReceiver)
      } catch (_: Throwable) {
      }
      receiverRegistered = false
    }
  }

  private fun respond(
    device: BluetoothDevice,
    requestId: Int,
    status: Int,
    offset: Int,
    value: ByteArray?,
  ) {
    val current = server ?: return
    val payload = when {
      value == null -> null
      offset > value.size -> null
      else -> value.copyOfRange(offset, value.size)
    }
    val finalStatus = if (payload == null && value != null) {
      BluetoothGatt.GATT_INVALID_OFFSET
    } else {
      status
    }
    try {
      current.sendResponse(device, requestId, finalStatus, offset, payload)
    } catch (_: Throwable) {
    }
  }

  private fun respondIfNeeded(
    device: BluetoothDevice,
    requestId: Int,
    responseNeeded: Boolean,
    status: Int,
  ) {
    if (responseNeeded) respond(device, requestId, status, 0, null)
  }

  private fun clearSlots() {
    slots.clear()
    descriptors.clear()
    reportReferences.clear()
    keyboardOutputCharacteristic = null
    batteryLevelCharacteristic = null
    batteryPowerStateCharacteristic = null
    clearHostFingerprintLocked()
  }

  private fun Intent.parcelableDevice(): BluetoothDevice? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
    } else {
      @Suppress("DEPRECATION")
      getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
    }
  }

  companion object {
    private const val NOTIFY_TIMEOUT_MS = 120L
    /**
     * BluetoothGattServer keeps a single pending service and overrides it if
     * another addService() arrives first (AOSP BluetoothGattServer.addService).
     * A bonded host can keep the stack busy in the Service Changed indication
     * for several seconds, so wait long enough for onServiceAdded before
     * adding the next service. Waiting is safe: activate() runs off the main
     * thread on the platform channel executor.
     */
    private const val SERVICE_ADD_TIMEOUT_MS = 15_000L
    private const val MAX_LINK_UPDATES = 8
    private val SESSION_MARKER_SERVICE: UUID =
      UUID.fromString("d7a1f0b2-3c4e-4f6a-9b8d-1e2f3a4b5c6d")
    private val SESSION_MARKER_CHARACTERISTIC: UUID =
      UUID.fromString("d7a1f0b2-3c4e-4f6a-9b8d-1e2f3a4b5c6e")

    fun isSupported(context: Context): Boolean {
      val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
      val adapter = manager?.adapter ?: return false
      return adapter.isMultipleAdvertisementSupported
    }

    fun hasPermissions(context: Context): Boolean {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
      return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED &&
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) ==
        PackageManager.PERMISSION_GRANTED
    }

    fun isEnabled(context: Context): Boolean {
      val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
      return manager?.adapter?.isEnabled == true
    }

    fun bondStateName(state: Int): String = when (state) {
      BluetoothDevice.BOND_NONE -> "none"
      BluetoothDevice.BOND_BONDING -> "bonding"
      BluetoothDevice.BOND_BONDED -> "bonded"
      else -> "unknown($state)"
    }

    fun advertiseErrorText(code: Int): String = when (code) {
      AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "already started"
      AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> "advertising data too large"
      AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "feature unsupported"
      AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> "internal error"
      AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "too many advertisers"
      else -> "unknown error"
    }
  }
}
