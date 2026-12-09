package org.kaijinlab.tap_ducky

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import io.flutter.plugin.common.EventChannel
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val STORAGE_IMAGE_NAME = "storage.img"
private const val STORAGE_WORK_IMAGE = "/data/local/tmp/tapducky-storage.img"

/** Bluetooth LE report pacing: hosts need a visible report state change. */
private const val BLE_MIN_REPORT_GAP_MS = 12L
private const val BLE_MEDIA_PRESS_MS = 30L

class GadgetManager(
  private val context: Context,
  private val log: LogBus,
) {
  private val main = Handler(Looper.getMainLooper())
  private val root = RootShell(log)
  private val storageMasterPath: String
    get() = File(context.filesDir, STORAGE_IMAGE_NAME).absolutePath

  /** Whether the TapDucky storage LUN is currently attached. */
  internal fun isAttackModeStorageActive(): Boolean = attackModeStorage

  /**
   * Change stamp for the working storage image. Host writes update the file
   * mtime/length, which drives WAIT_FOR_STORAGE_ACTIVITY/INACTIVITY.
   */
  internal fun storageImageStamp(): Long? {
    val file = File(STORAGE_WORK_IMAGE)
    if (!file.isFile) return null
    return file.lastModified() * 1_000_003L + file.length()
  }

  /** Stage the kernel-writable image copy outside the USB-critical section. */
  private fun stageStorageWorkImage(): Boolean {
    val result = root.exec(
      """
      set -e
      WORK='$STORAGE_WORK_IMAGE'
      MASTER='$storageMasterPath'
      VALID=0
      if [ -f "${'$'}WORK" ] && [ ! "${'$'}MASTER" -nt "${'$'}WORK" ] &&
        [ "${'$'}(wc -c < "${'$'}WORK")" = "${'$'}(wc -c < "${'$'}MASTER")" ] &&
        dd if="${'$'}WORK" bs=1 skip=54 count=8 2>/dev/null | grep -q FAT16; then
        VALID=1
      fi
      if [ "${'$'}VALID" = 0 ]; then
        rm -f "${'$'}WORK.tmp"
        cp "${'$'}MASTER" "${'$'}WORK.tmp"
        mv "${'$'}WORK.tmp" "${'$'}WORK"
      fi
      chmod 600 "${'$'}WORK" 2>/dev/null || true
      [ -f "${'$'}WORK" ]
      """.trimIndent(),
      timeoutSec = 20,
    )
    if (!result.ok) {
      log.logError("attackmode", "Could not stage the storage image: ${result.stderr.trim()}")
      return false
    }
    return true
  }

  /** Fold target-written data back into the app-private master image. */
  private fun syncStorageWorkImage() {
    val uid = android.os.Process.myUid()
    val result = synchronized(storageImageLock) {
      root.exec(
        """
        if [ -f '$STORAGE_WORK_IMAGE' ]; then
          cp '$STORAGE_WORK_IMAGE' '$storageMasterPath.tmp' &&
            chown $uid:$uid '$storageMasterPath.tmp' &&
            chmod 600 '$storageMasterPath.tmp' &&
            mv '$storageMasterPath.tmp' '$storageMasterPath' &&
            rm -f '$STORAGE_WORK_IMAGE'
        fi
        """.trimIndent(),
        timeoutSec = 20,
      )
    }
    if (!result.ok) {
      log.logError("attackmode", "Could not save the storage image: ${result.stderr.trim()}")
    }
  }

  /**
   * The master image must stay readable and writable by the app. The root
   * staging path copies it back as root, which would otherwise lock the app
   * (and the storage/loot screen) out of its own image after a STORAGE run.
   */
  private fun ensureStorageImageOwnership(): Boolean {
    val image = File(context.filesDir, STORAGE_IMAGE_NAME)
    if (!image.exists() || (image.canRead() && image.canWrite())) return true
    val uid = android.os.Process.myUid()
    val result = root.exec(
      "chown $uid:$uid '${image.absolutePath}' && chmod 600 '${image.absolutePath}'",
      timeoutSec = 5,
      logOutput = false,
    )
    if (!result.ok) {
      log.logError("storage", "Could not repair storage image ownership: ${result.stderr.trim()}")
    }
    return result.ok
  }

  /**
   * Read-only overview of the app-managed mass-storage image for the
   * storage/loot screen. The image master is only current while the LUN is
   * detached; [attached] lets the UI explain that host writes are folded back
   * when the session detaches.
   */
  fun storageOverview(limit: Int = 2_000): Map<String, Any?> {
    val image = File(context.filesDir, STORAGE_IMAGE_NAME)
    val attached = attackModeStorage || prefs.storageLunAttached
    val executionActive = synchronized(executionLock) { activeExecutionId != null }
    val overview = LinkedHashMap<String, Any?>()
    overview["exists"] = image.isFile
    overview["attached"] = attached
    overview["executionActive"] = executionActive
    overview["path"] = image.absolutePath
    overview["configuredSizeBytes"] = prefs.storageImageSizeBytes
    synchronized(storageImageLock) {
      if (!image.isFile) return overview
      if (!ensureStorageImageOwnership()) {
        overview["readable"] = false
        return overview
      }

      val listing = Fat16Image.open(image)?.list(limit.coerceIn(1, 2_000))
      if (listing == null) {
        overview["readable"] = false
        return overview
      }
      overview["readable"] = true
      overview["totalBytes"] = listing.totalBytes
      overview["usedBytes"] = listing.usedBytes
      overview["freeBytes"] = listing.freeBytes
      overview["fileCount"] = listing.fileCount
      overview["directoryCount"] = listing.directoryCount
      overview["truncated"] = listing.truncated
      overview["entries"] = listing.entries.map { entry ->
        linkedMapOf<String, Any?>(
          "name" to entry.name,
          "path" to entry.path,
          "sizeBytes" to entry.sizeBytes,
          "directory" to entry.directory,
          "modifiedEpochMs" to entry.modifiedEpochMs,
        )
      }
      return overview
    }
  }

  /** Copy a file listed by [storageOverview] into the app cache for sharing. */
  fun exportStorageFile(relativePath: String): String? {
    if (relativePath.isBlank()) return null
    val image = File(context.filesDir, STORAGE_IMAGE_NAME)
    synchronized(storageImageLock) {
      if (!image.isFile) return null
      if (!ensureStorageImageOwnership()) return null
      val reader = Fat16Image.open(image) ?: return null
      val listing = reader.list() ?: return null
      val normalized = relativePath.replace('\\', '/').trimStart('/')
      val entry = listing.entries.firstOrNull {
        !it.directory && it.path.equals(normalized, ignoreCase = true)
      } ?: return null
      val target = uniqueExportFile(exportDirectory("storage"), sanitizeExportName(entry.name))
      if (!reader.export(entry, target)) {
        log.logError("storage", "Could not export ${entry.path}")
        return null
      }
      log.log("storage", "Exported ${entry.path} to ${target.absolutePath}")
      return target.absolutePath
    }
  }

  /**
   * Recreate the storage image as an empty FAT16 volume. Refused while the
   * LUN is attached or a script is running, because the host may be writing
   * the working copy or a payload may be about to stage it.
   */
  @Synchronized
  fun resetStorageImage(): Boolean {
    synchronized(storageImageLock) {
      if (attackModeStorage || prefs.storageLunAttached) {
        log.logError("storage", "Cannot format the image while the storage LUN is attached")
        return false
      }
      if (synchronized(executionLock) { activeExecutionId != null }) {
        log.logError("storage", "Cannot format the image while a script is running")
        return false
      }
      if (!ensureStorageImageOwnership()) {
        log.logError("storage", "Could not access the storage image")
        return false
      }
      val image = File(context.filesDir, STORAGE_IMAGE_NAME)
      val sizeBytes = prefs.storageImageSizeBytes
      val formatted = StorageImage.formatFat16(image, sizeBytes)
      if (formatted) {
        // A work copy left behind by an interrupted detach would otherwise be
        // reused by the next STORAGE run and resurrect the erased files.
        val cleanup =
          root.exec("rm -f '$STORAGE_WORK_IMAGE'", timeoutSec = 5, logOutput = false)
        if (!cleanup.ok) {
          log.logError(
            "storage",
            "Could not remove the stale work image: ${cleanup.stderr.trim()}",
          )
        }
        log.log("storage", "Formatted the storage image ($sizeBytes bytes)")
      } else {
        log.logError("storage", "Could not format the storage image")
      }
      return formatted
    }
  }

  /** Persist the image size used by the next create or format. */
  @Synchronized
  fun setStorageImageSize(sizeBytes: Long): Boolean {
    if (sizeBytes < StorageImage.MIN_SIZE_BYTES || sizeBytes > StorageImage.MAX_SIZE_BYTES) {
      log.logError("storage", "Unsupported storage image size: $sizeBytes bytes")
      return false
    }
    prefs.storageImageSizeBytes = sizeBytes
    log.log("storage", "Storage image size set to $sizeBytes bytes")
    return true
  }

  /**
   * Current loot file plus a bounded preview. EXFIL appends 16-bit little-endian
   * values and keystroke reflection appends packed lock bits, so the UI offers
   * raw hex, ASCII and UTF-16LE views.
   */
  fun lootOverview(previewLimit: Int = 4_096): Map<String, Any?> {
    val file = File(context.filesDir, "loot.bin")
    val limit = previewLimit.coerceIn(0, 64 * 1024)
    val exists = file.isFile
    var preview = ByteArray(0)
    if (exists && limit > 0) {
      try {
        file.inputStream().use { input ->
          val buffer = ByteArray(limit)
          var total = 0
          while (total < limit) {
            val read = input.read(buffer, total, limit - total)
            if (read < 0) break
            total += read
          }
          preview = buffer.copyOf(total)
        }
      } catch (e: Exception) {
        log.logError("exfil", "Could not read loot.bin: ${e.message}")
      }
    }
    val size = if (exists) file.length() else 0L
    return linkedMapOf(
      "exists" to exists,
      "path" to file.absolutePath,
      "sizeBytes" to size,
      "modifiedEpochMs" to if (exists) file.lastModified() else null,
      "preview" to preview,
      "previewTruncated" to (size > preview.size),
      "reflectionActive" to
        (exfilReflectionProcess != null || exfilReflectionThread?.isAlive == true),
    )
  }

  /** Copy loot.bin into the app cache for sharing and return its path. */
  fun exportLoot(): String? {
    val source = File(context.filesDir, "loot.bin")
    if (!source.isFile) return null
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    val target = uniqueExportFile(exportDirectory("loot"), "loot-$stamp.bin")
    return try {
      source.copyTo(target, overwrite = false)
      log.log("exfil", "Exported loot.bin to ${target.absolutePath}")
      target.absolutePath
    } catch (e: Exception) {
      target.delete()
      log.logError("exfil", "Could not export loot.bin: ${e.message}")
      null
    }
  }

  /** Delete loot.bin. Refused while the reflection reader is appending to it. */
  fun clearLoot(): Boolean {
    synchronized(exfilReflectionLock) {
      if (exfilReflectionProcess != null || exfilReflectionThread?.isAlive == true) {
        log.logError("exfil", "Cannot clear loot.bin while keystroke reflection is active")
        return false
      }
      // Serialize with both EXFIL appends and reflected bytes so a clear
      // cannot race an in-flight write into an unlinked file.
      synchronized(exfilFileLock) {
        val file = File(context.filesDir, "loot.bin")
        val cleared = !file.exists() || file.delete()
        if (cleared) log.log("exfil", "Cleared loot.bin")
        return cleared
      }
    }
  }

  private fun exportDirectory(kind: String): File =
    File(context.cacheDir, "exports/$kind").apply { mkdirs() }

  private fun uniqueExportFile(directory: File, name: String): File {
    var candidate = File(directory, name)
    if (!candidate.exists()) return candidate
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val extension = if (dot > 0) name.substring(dot) else ""
    var index = 1
    while (candidate.exists()) {
      candidate = File(directory, "$base-$index$extension")
      index++
    }
    return candidate
  }

  private fun sanitizeExportName(name: String): String {
    val cleaned = name
      .replace(Regex("[^A-Za-z0-9._ ()-]"), "_")
      .trim()
      .take(80)
      .ifBlank { "file" }
    return if (cleaned == "." || cleaned == "..") "file" else cleaned
  }

  private val hostOsObserver = UsbHostOsObserver(root, log, File(context.filesDir, "qualcomm-usb-capture"))
  private val prefs = Prefs(context)
  private val usbDataMarker = java.io.File(context.filesDir, "resume-usb-data")
  private val udcNameRegex = Regex("^[A-Za-z0-9._-]+$")

  private val keyboardTimingLock = Any()
  @Volatile private var keyboardTiming = KeyboardReportTiming(
    prefs.typingSpeedFactor.toDouble(),
    prefs.riskyFastMode,
  )

  private val maxTypedCharsPerBatch: Int = 60
  private val flushEveryChars: Int = 120
  private val flushDelayMs: Long = 12
  private val PREPARED_LAYOUT_VERSION = 2
  private var keyboardMapper: KeyboardMapper = KeyboardMapper(KeyboardLayout.LAYOUT_US)

  private var polling = false
  private var hostConfigurationRequestCount: Int = 0
  @Volatile private var scriptConfigurationRaw: Int = 0
  @Volatile private var scriptConfigurationBase: Int = 0
  @Volatile private var attackModeDetached = prefs.attackModeDetached
  @Volatile private var attackModeStorage = false
  @Volatile private var attackModeBaseline: AttackModeIdentity? = null
  @Volatile private var attackModeIdentity: AttackModeIdentity? = null
  private var savedAttackModeIdentity: AttackModeIdentity? = null
  private var savedAttackModeDetached = false
  private var savedAttackModeStorage = false
  @Volatile private var scriptJitterActive: (() -> Boolean)? = null
  @Volatile private var scriptJitterDelay: ((Int) -> Int)? = null

  private val execSinkRef = AtomicReference<EventChannel.EventSink?>(null)
  private val executionLock = Any()
  private var activeExecutionId: String? = null
  private var cancelledExecutionId: String? = null
  private var pendingCancelledExecutionId: String? = null
  private var buttonPrompt: DuckyButtonPrompt? = null
  private var scriptButton: DuckyScriptVariables? = null
  private var activeKeyboardMarker: File? = null
  private val keyboardMarkerForWorker = ThreadLocal<File>()

  private var hidActiveGraceMs: Long = 1500
  private var unicodeFallbackMode: String = "warn"
  @Volatile private var cachedUsleepSupport: Boolean? = null
  @Volatile private var calibratedDelayFloorUs: Int? = null

  private var keyboardMayBeHeld = false
  private var mouseButtonsMayBeHeld = false

  private val lockReadLock = Any()
  @Volatile private var hostLockBits: Int? = null
  @Volatile private var hostLockReplySeen = false
  @Volatile private var hostLockReadAtMs = 0L
  private val storageImageLock = Any()
  private val exfilFileLock = Any()
  private val exfilReflectionLock = Any()
  private val bleLedLock = Any()
  private val bleHid: BleHidServer by lazy {
    BleHidServer(context, log, object : BleHidServer.Listener {
      override fun onBleStateChanged() {
        refreshAndEmitStatus()
        // The classifier needs a settle window after the host's last GATT
        // write, so the status emitted above can still be undecided. Always
        // re-emit once the window has passed; relying on the emit path to
        // schedule this misses the final host event when the detection
        // window is already closed (for example after an inherited bond).
        if (bleSession && bleHid.isConnected()) scheduleBleHostOsRefresh()
      }

      override fun onBleLedReport(bits: Int) {
        handleBleLedReport(bits)
      }
    })
  }
  @Volatile private var bleSession = false
  @Volatile private var bleOsRefreshScheduled = false
  @Volatile private var bleDetached = false
  @Volatile private var bleReflectionPacker: ReflectionBitPacker? = null
  @Volatile private var savedBleDetached = false
  @Volatile private var exfilReflectionProcess: Process? = null
  @Volatile private var exfilReflectionThread: Thread? = null
  @Volatile private var exfilReflectionPacker: ReflectionBitPacker? = null
  @Volatile private var savedHostLockBits: Int? = null

  class HidWriteException(
    val errorCode: String,
    message: String
  ) : RuntimeException(message)

  enum class UsbRestorePhase { RESTORING, WAITING_FOR_UNPLUG, VERIFYING, VERIFIED, FINISHED, FAILED }

  data class Status(
    val rootAvailable: Boolean,
    val supportAvailable: Boolean,
    val udcList: List<String>,
    val state: String,
    val activeProfileId: String?,
    val message: String?,
    val keyboardWriterReady: Boolean,
    val mouseWriterReady: Boolean,
    val deviceConnected: Boolean,
    val udcState: String?,
    val hostConfigurationRequestCount: Int,
    val activeRoleType: String? = null,
    val desiredArmed: Boolean = false,
    val gadgetBound: Boolean = false,
    val prepared: Boolean = false,
    val pcConnected: Boolean = false,
    val inferredHostOs: String? = null,
    val hostOsDetectionAvailable: Boolean = false,
    val hostOsDetecting: Boolean = false,
    val scriptVid: Int? = null,
    val scriptPid: Int? = null,
    val scriptAttackMode: Int? = null,
    val usbRestorePhase: UsbRestorePhase? = null,
    val scriptConfigurationRequestCount: Int = 0,
    val transport: String = "usb",
    val bleSupported: Boolean = false,
    val bleEnabled: Boolean = false,
    val blePermissionGranted: Boolean = false,
    val bleAdvertising: Boolean = false,
    val bleConnected: Boolean = false,
    val bleBonded: Boolean = false,
    val bleDeviceName: String? = null,
    val bleError: String? = null,
  ) {
    val isActive: Boolean get() = desiredArmed

    internal fun withoutScriptUsbInfo(): Status = copy(
      scriptVid = null,
      scriptPid = null,
      scriptAttackMode = null,
    )

    fun toMap(): Map<String, Any?> = mapOf(
      "rootAvailable" to rootAvailable,
      "supportAvailable" to supportAvailable,
      "udcList" to udcList,
      "state" to state,
      "isActive" to isActive,
      "desiredArmed" to desiredArmed,
      "gadgetBound" to gadgetBound,
      "prepared" to prepared,
      "activeProfileId" to activeProfileId,
      "activeRoleType" to activeRoleType,
      "message" to message,
      "keyboardWriterReady" to keyboardWriterReady,
      "mouseWriterReady" to mouseWriterReady,
      "deviceConnected" to deviceConnected,
      "pcConnected" to pcConnected,
      "inferredHostOs" to inferredHostOs,
      "hostOsDetectionAvailable" to hostOsDetectionAvailable,
      "hostOsDetecting" to hostOsDetecting,
      "udcState" to udcState,
      "hostConfigurationRequestCount" to hostConfigurationRequestCount,
      "scriptConfigurationRequestCount" to scriptConfigurationRequestCount,
      "usbRestorePhase" to usbRestorePhase?.name,
      "transport" to transport,
      "bleSupported" to bleSupported,
      "bleEnabled" to bleEnabled,
      "blePermissionGranted" to blePermissionGranted,
      "bleAdvertising" to bleAdvertising,
      "bleConnected" to bleConnected,
      "bleBonded" to bleBonded,
      "bleDeviceName" to bleDeviceName,
      "bleError" to bleError,
    )
  }

  private val statusRef = AtomicReference(
    Status(
      rootAvailable = false,
      supportAvailable = false,
      udcList = emptyList(),
      state = "IDLE",
      activeProfileId = null,
      message = null,
      keyboardWriterReady = false,
      mouseWriterReady = false,
      deviceConnected = false,
      udcState = null,
      hostConfigurationRequestCount = 0,
    )
  )

  @Volatile private var prepareAttempted = false
  @Volatile private var deferredPreparationUdc: String? = null
  @Volatile private var preparing = false
  @Volatile private var desiredProfile: Configfs.ParsedProfile? = null
  private var restoreAttempted = false
  private var restoreDeferred = false
  private var separateSessionReady = false
  private var startupSeparateRecovery = prefs.pendingSeparateGadget
  private val pendingUsbRecovery: Boolean
    get() = prefs.pendingSharedGadget || prefs.pendingSeparateGadget
  private val lifecycleExecutor = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()

  private val sinkRef = AtomicReference<EventChannel.EventSink?>(null)

  init {
    if (startupSeparateRecovery) {
      prefs.armed = false
      prepareAttempted = true
    }
    lifecycleExecutor.execute { refreshAndEmitStatus() }
    if (prefs.attackModeSpoofActive) {
      lifecycleExecutor.execute { restorePersistedAttackModeState() }
    }
  }

  fun attachStatusSink(sink: EventChannel.EventSink) {
    sinkRef.set(sink)
    val snap = statusRef.get().toMap()
    main.post {
      try {
        sink.success(snap)
      } catch (_: Throwable) {
      }
    }
  }

  fun detachStatusSink() {
    sinkRef.set(null)
  }

  fun attachExecSink(sink: EventChannel.EventSink): Unit = synchronized(executionLock) {
    if (execSinkRef.getAndSet(sink) != null) cancelPendingButtonPrompt()
  }

  fun detachExecSink(sink: EventChannel.EventSink): Unit = synchronized(executionLock) {
    if (execSinkRef.compareAndSet(sink, null)) cancelPendingButtonPrompt()
  }

  private fun cancelPendingButtonPrompt() {
    val prompt = buttonPrompt ?: return
    cancelledExecutionId = activeExecutionId
    prompt.cancel()
  }

  fun cancelExecution(executionId: String?) {
    requestExecutionCancellation(executionId?.takeUnless { it == "*" })
    emitExec(
      mapOf(
        "type" to "cancel_requested",
        "executionId" to (executionId ?: "*"),
        "timestampMs" to System.currentTimeMillis(),
      )
    )
  }

  internal fun enableScriptButton(executionId: String, variables: DuckyScriptVariables): Boolean = synchronized(executionLock) {
    if (activeExecutionId != executionId || cancelledExecutionId == executionId) return@synchronized false
    scriptButton = variables
    true
  }

  fun pressScriptButton(executionId: String): Boolean = synchronized(executionLock) {
    if (activeExecutionId != executionId || cancelledExecutionId == executionId || buttonPrompt != null) {
      return@synchronized false
    }
    scriptButton?.tryRecordButtonPress(android.os.SystemClock.elapsedRealtime()) == true
  }

  internal fun beginButtonPrompt(
    executionId: String,
    variables: DuckyScriptVariables,
  ): DuckyButtonPrompt? = synchronized(executionLock) {
    check(activeExecutionId == executionId && buttonPrompt == null)
    if (execSinkRef.get() == null) return@synchronized null
    val now = android.os.SystemClock.elapsedRealtime()
    val cooldown = variables.buttonCooldownRemainingMs(now)
    DuckyButtonPrompt(
      executionId,
      java.util.UUID.randomUUID().toString(),
      availableAtMs = now + cooldown,
      cooldownMs = cooldown,
    ).also { buttonPrompt = it }
  }

  fun confirmButtonPrompt(executionId: String, promptId: String): Boolean = synchronized(executionLock) {
    if (activeExecutionId != executionId || cancelledExecutionId == executionId) return@synchronized false
    buttonPrompt?.confirm(executionId, promptId, android.os.SystemClock.elapsedRealtime()) == true
  }

  internal fun endButtonPrompt(promptId: String) = synchronized(executionLock) {
    if (buttonPrompt?.id == promptId) {
      buttonPrompt = null
    }
  }

  private fun requestExecutionCancellation(executionId: String? = null) {
    synchronized(executionLock) {
      val active = activeExecutionId
      if (executionId != null && executionId != active) {
        pendingCancelledExecutionId = executionId
        return
      }
      if (active == null) return
      cancelledExecutionId = active
      buttonPrompt?.cancel()
      activeKeyboardMarker?.let { marker ->
        if (!marker.delete() && marker.exists()) {
          log.logError("kbd", "Could not cancel the active keyboard batch")
        }
      }
    }
  }

  fun getStatusSnapshot(): Status {
    return refreshAndEmitStatus()
  }

  @Synchronized
  fun refreshAndEmitStatus(): Status {
    val current = statusRef.get()
    if (bleSession) {
      emitBleStatus(current)
      return statusRef.get()
    }
    if (prefs.armed && prefs.desiredRole == "ble_hid") {
      // The GATT server lives in this process; a restart cannot restore it.
      prefs.armed = false
      prefs.desiredRole = null
      log.log("ble", "Bluetooth LE session ended with the app process; arm again")
    }
    val rootOk = checkRoot()
    if (rootOk) resumeUsbDataIfNeeded()
    val configfsOk = rootOk && ensureConfigfsAvailable()
    val udcs = if (rootOk) listUdcs() else emptyList()
    val supportOk = rootOk && configfsOk && udcs.isNotEmpty()

    if (supportOk && startupSeparateRecovery) {
      startupSeparateRecovery = false
      restoreStockUsb()
      return statusRef.get()
    }

    if (prefs.armed && supportOk) {
      hostOsObserver.start(udcs.filterNot { it.startsWith("dummy") }.singleOrNull())
    } else {
      hostOsObserver.stop()
    }
    val next = readPhysicalStatus(current.copy(
      rootAvailable = rootOk,
      supportAvailable = supportOk,
      udcList = udcs,
    ))
    statusRef.set(next)
    emit(next)
    if (supportOk && !polling) startUdcPolling()
    return next
  }

  private fun foreignUsbSession(): UsbPeerSession? {
    val result = root.exec(UsbPeerSession.buildInventoryScript(), timeoutSec = 5, logOutput = false)
    check(result.ok) { "Could not verify USB session ownership." }
    return UsbPeerSession.parse(result.stdout).firstOrNull { it.owner != "tapducky" }
  }

  private fun readPhysicalStatus(current: Status): Status {
    if (current.supportAvailable) {
      try {
        val peer = foreignUsbSession()
        if (peer != null) return current.copy(
          state = "EXTERNAL", activeProfileId = null, desiredArmed = false,
          keyboardWriterReady = false, mouseWriterReady = false,
          gadgetBound = false, prepared = false, deviceConnected = false,
          inferredHostOs = null, hostOsDetectionAvailable = false, hostOsDetecting = false,
          message = "USB gadget enabled by " + peer.displayName +
            ". Stop it in that app before switching.",
        )
      } catch (failure: Throwable) {
        return current.copy(state = "ERROR", keyboardWriterReady = false, mouseWriterReady = false,
          message = failure.message ?: "Could not verify USB session ownership.")
      }
    }
    val dir = prefs.pendingGadgetDir.takeIf { pendingUsbRecovery }
      ?: prefs.activeGadgetDir.takeIf { prefs.preparedVersion == PREPARED_LAYOUT_VERSION }
    val session = when {
      current.supportAvailable && dir != null -> probeSavedSession(dir)
      dir == null && !prefs.armed && !pendingUsbRecovery -> SessionProbe.Unbound
      else -> SessionProbe.Unknown
    }
    val probe = session as? SessionProbe.Bound
    val udcState = probe?.udcState ?: if (current.supportAvailable) pollUdcState() else null
    val connected = probe?.udcState == "configured" && probe.devicesReady
    val pcConnected = when (udcState) {
      "default", "addressed", "configured", "suspended" -> true
      "not attached" -> false
      else -> context.registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE"))
        ?.getBooleanExtra("connected", false) == true
    }
    if (probe != null && dir != null && (!prefs.pendingSeparateGadget || separateSessionReady) && (prefs.activeGadgetDir != dir ||
      prefs.activeRoleType != probe.role || prefs.activeKeyboardDev != probe.keyboard ||
      prefs.activeMouseDev != probe.mouse || prefs.activeMediaDev != probe.media)
    ) {
      prefs.setActive(
        prefs.activeProfileId.takeIf { prefs.activeGadgetDir == dir }
          ?: prefs.pendingProfileId ?: "recovered:$dir", probe.role, dir,
        probe.keyboard, probe.mouse, probe.media,
      )
    }
    if (connected && !current.deviceConnected) {
      hostConfigurationRequestCount += 1
      if (!prefs.armed) releaseHeldInputBestEffort()
      log.log("udc", "TapDucky configured by host (cfgReq=$hostConfigurationRequestCount)")
    } else if (!connected && current.deviceConnected) {
      synchronized(executionLock) { cancelPendingButtonPrompt() }
      log.log("udc", "TapDucky no longer configured (state=${udcState ?: "unknown"})")
    }
    // A failed probe does not establish whether the host still sees held input.
    if (udcState == "not attached") {
      keyboardMayBeHeld = false
      mouseButtonsMayBeHeld = false
    }
    if (current.gadgetBound && probe == null && !prefs.pendingSeparateGadget) prepareAttempted = false

    val armed = prefs.armed
    val fingerprint = if (armed && connected) hostOsObserver.read() else null
    if (armed && connected) scriptConfigurationRaw = hostOsObserver.configurationRequestCount
    val error = armed && probe == null && current.state == "ERROR"
    val state = when {
      !armed && pendingUsbRecovery -> "RESTORING"
      !armed -> "IDLE"
      error -> "ERROR"
      probe != null -> "ACTIVE"
      else -> "ARMING"
    }
    return current.copy(
      state = state,
      activeProfileId = prefs.activeProfileId.takeIf { probe != null },
      message = current.message.takeUnless { current.state == "EXTERNAL" }?.takeIf {
        error || (armed && probe == null) || (!armed && (pendingUsbRecovery || current.state == "IDLE"))
      },
      keyboardWriterReady = armed && connected && probe?.keyboard != null,
      mouseWriterReady = armed && connected && probe?.mouse != null,
      deviceConnected = connected,
      pcConnected = pcConnected,
      inferredHostOs = fingerprint?.os,
      hostOsDetectionAvailable = armed && hostOsObserver.available,
      hostOsDetecting = fingerprint?.detecting == true,
      scriptVid = session.vid,
      scriptPid = session.pid,
      scriptAttackMode = session.scriptAttackMode,
      udcState = udcState,
      hostConfigurationRequestCount = hostConfigurationRequestCount,
      scriptConfigurationRequestCount = (scriptConfigurationRaw - scriptConfigurationBase).coerceAtLeast(0),
      activeRoleType = probe?.role,
      desiredArmed = armed,
      gadgetBound = probe != null,
      prepared = probe != null,
      usbRestorePhase = when {
        armed -> null
        pendingUsbRecovery -> current.usbRestorePhase ?: UsbRestorePhase.RESTORING
        else -> current.usbRestorePhase
      },
    )
  }

  fun checkRoot(): Boolean = root.hasRoot()

  fun checkSupport(): Boolean {
    if (!checkRoot()) return false
    if (!ensureConfigfsAvailable()) return false
    return listUdcs().isNotEmpty()
  }

  fun listUdcs(): List<String> {
    val r = root.exec("ls -1 /sys/class/udc 2>/dev/null || true")
    val items = r.stdout
      .lineSequence()
      .map { it.trim().trim('\r') }
      .filter { it.isNotBlank() }
      .filter { udcNameRegex.matches(it) }
      .toList()
    if (items.isNotEmpty()) return items

    val p = root.exec("getprop sys.usb.controller 2>/dev/null || true")
    val lines = p.stdout
      .lineSequence()
      .map { it.trim().trim('\r') }
      .filter { it.isNotBlank() }
      .toList()
    val direct = lines.firstOrNull { udcNameRegex.matches(it) }
    if (!direct.isNullOrBlank()) return listOf(direct)

    val dumpLine = lines.firstOrNull { it.startsWith("[sys.usb.controller]") }
    if (!dumpLine.isNullOrBlank()) {
      val m = Regex("\\[sys\\.usb\\.controller\\]: \\[(.*)]").find(dumpLine)
      val v = m?.groupValues?.getOrNull(1)?.trim()
      if (!v.isNullOrBlank() && udcNameRegex.matches(v)) return listOf(v)
    }
    return emptyList()
  }

  fun setKeyboardLayout(layout: Int) {
    keyboardMapper = KeyboardMapper(layout)
    log.log("keyboard", "Layout changed to: ${KeyboardLayout.getLayoutName(layout)}")
  }

  @Synchronized
  fun setBleAdvertisedName(raw: String?) {
    val name = BleHidSpec.normalizeDeviceName(raw)
    prefs.bleAdvertisedName = name
    if (bleSession) bleHid.setAdvertisedName(name)
    log.log("ble", "Advertised name set to $name")
  }

  fun getTypingSpeedFactor(): Double = keyboardTiming.factor

  fun setTypingSpeedFactor(factor: Double): Double = synchronized(keyboardTimingLock) {
    val timing = KeyboardReportTiming(factor, keyboardTiming.allowShorterTimings)
    prefs.typingSpeedFactor = timing.factor.toFloat()
    keyboardTiming = timing
    log.log("kbd", "Typing speed factor set to ${timing.factor}")
    timing.factor
  }

  fun setHidGraceWindowMs(ms: Long): Long {
    val clamped = ms.coerceIn(0L, 5000L)
    hidActiveGraceMs = clamped
    log.log("hid", "Grace window set to ${clamped}ms")
    return clamped
  }

  fun setUnicodeFallbackMode(mode: String): String {
    val normalized = mode.trim().lowercase(Locale.US)
    unicodeFallbackMode = when (normalized) {
      "skip", "warn", "ascii" -> normalized
      else -> "warn"
    }
    log.log("kbd", "Unicode fallback mode set to $unicodeFallbackMode")
    return unicodeFallbackMode
  }

  fun setRiskyFastMode(enabled: Boolean) = synchronized(keyboardTimingLock) {
    prefs.riskyFastMode = enabled
    keyboardTiming = KeyboardReportTiming(keyboardTiming.factor, enabled)
    log.log("kbd", if (enabled) "Risky fast mode enabled" else "Risky fast mode disabled")
  }

  fun estimateKeyTapDurationMs(): Long {
    val timing = keyboardTiming
    val interUs = effectiveDelayUsForEstimate(timing.interKeyUs)
    val downUs = effectiveDelayUsForEstimate(timing.holdUs())
    val overheadUs = timing.estimatedReportOverheadUs * 3
    val totalUs = interUs + downUs + overheadUs
    return kotlin.math.max(0L, (totalUs / 1000.0).roundToInt().toLong())
  }

  private fun estimateTypeStringDurationMs(text: String, perCharDelayMs: Int, mapper: KeyboardMapper): Long {
    if (text.isEmpty()) return 0
    val timing = keyboardTiming
    val interUs = effectiveDelayUsForEstimate(timing.interKeyUs)
    val downUs = effectiveDelayUsForEstimate(timing.holdUs())
    var strokes = 0
    var pauses = 0
    for (ch in text) {
      val direct = mapper.getStrokeForChar(ch)
      if (direct != null) {
        strokes += if (direct.terminatorKeyCode == null) 1 else 2
        pauses++
        continue
      }
      val composed = ArrayList<KeyStroke>(2)
      if (addComposedUnicodeStrokes(ch, composed, mapper)) {
        strokes += composed.size + composed.count { it.terminatorKeyCode != null }
        pauses++
        continue
      }
      val fallback = countFallbackChars(ch, mapper)
      strokes += fallback
      pauses += fallback
    }
    if (strokes <= 0) return 0
    val baseMs = ((interUs + downUs).toLong() * strokes) / 1000.0
    val delayMs = perCharDelayMs.coerceAtLeast(0) * pauses.toLong()
    val reportCount = 1L + (strokes.toLong() * 2L)
    val overheadMs = (reportCount * timing.estimatedReportOverheadUs) / 1000.0
    var extraMs = 0L
    if (perCharDelayMs <= 0 && flushEveryChars > 0 && flushDelayMs > 0) {
      val flushes = text.length / flushEveryChars
      extraMs = flushes * flushDelayMs
    }
    return baseMs.roundToInt().toLong() + delayMs + extraMs + overheadMs.roundToInt().toLong()
  }

  @Synchronized
  fun activate(profileMap: Map<*, *>) {
    if (profileMap["roleType"]?.toString() == "ble_hid") {
      activateBle(profileMap)
      return
    }
    if (bleSession) {
      // A dormant Bluetooth LE server cannot coexist with the USB status
      // branch; stop it before configuring USB.
      bleHid.stop()
      bleSession = false
      bleDetached = false
    }
    if (pendingUsbRecovery && (!prefs.armed || (prefs.pendingSeparateGadget && !separateSessionReady))) {
      setError("USB recovery is pending. Disarm to restore the original USB configuration before arming.")
      return
    }
    val profile = parseProfile(profileMap)
    if (checkRoot()) {
      try {
        if (foreignUsbSession() != null) {
          refreshAndEmitStatus()
          return
        }
      } catch (failure: Throwable) {
        setError(failure.message ?: "Could not verify USB session ownership.")
        return
      }
    }
    desiredProfile = profile
    prefs.armed = true
    if (attackModeStorage || prefs.storageLunAttached) {
      // A previous run (possibly from a dead process) may have left the
      // TapDucky mass-storage LUN linked. Remove it before this session.
      val dir = prefs.pendingGadgetDir ?: prefs.activeGadgetDir
      val udc = prefs.sharedController ?: prefs.originalStockUdc ?: ""
      if (dir != null && dir.matches(Regex("[A-Za-z0-9._-]+"))) {
        val cleanup = root.exec(
          buildAttackModeStorageScript(
            dir,
            udc,
            storage = false,
            storageImage = STORAGE_WORK_IMAGE,
          ),
          timeoutSec = 30,
        )
        if (cleanup.ok || cleanup.stdout.contains("reenumerated:")) {
          attackModeStorage = false
          prefs.setStorageLunAttached(false)
          syncStorageWorkImage()
        } else {
          log.logError("attackmode", "Could not detach the storage LUN: ${cleanup.stderr.trim()}")
        }
      }
    }
    if (attackModeIdentity != null) {
      // A previous payload may have ended while a spoofed identity was still
      // applied. Put the session baseline back before the gadget is reused.
      if (writeAttackModeBaseline(attackModeBaseline)) {
        prefs.setAttackModeSpoof(false, null)
      }
      attackModeIdentity = null
    }
    if (prefs.attackModeSpoofActive) {
      restorePersistedAttackModeState()
    }
    attackModeBaseline = null
    savedAttackModeIdentity = null
    savedAttackModeDetached = false
    savedAttackModeStorage = false
    if (attackModeDetached) {
      // A previous payload may have ended while ATTACKMODE OFF left the port
      // disconnected. Reconnect before this session can use the gadget again.
      attackModeDetached = !reattachAttackModeUsb()
      prefs.setAttackModeDetached(attackModeDetached)
    }
    statusRef.updateAndGet { it.copy(usbRestorePhase = null) }
    prefs.desiredRole = profile.roleType
    prepareAttempted = false

    if (!checkRoot()) {
      setError("Root not available (su denied).")
      return
    }
    if (!checkSupport()) {
      setError("USB gadget support not detected (configfs/UDC missing).")
      return
    }

    val refreshed = refreshAndEmitStatus()
    if (refreshed.state == "EXTERNAL") {
      prefs.armed = false
      return
    }
    if (refreshed.gadgetBound) {
      setState("ACTIVE", prefs.activeProfileId ?: profile.id, null)
      startForeground("TapDucky USB ready")
      log.log("gadget", "Armed logical session; prepared USB gadget stays bound")
      return
    }

    prepareStock(profile, allowConnected = true)
  }

  private fun activateBle(profileMap: Map<*, *>) {
    if (bleSession && prefs.armed) return
    if (prefs.armed) {
      setError("Disarm the current session before arming Bluetooth LE.")
      return
    }
    if (!BleHidServer.hasPermissions(context)) {
      setError("Bluetooth permissions are not granted.")
      return
    }
    if (!BleHidServer.isEnabled(context)) {
      setError("Bluetooth is turned off.")
      return
    }
    if (!BleHidServer.isSupported(context)) {
      setError("Bluetooth LE advertising is not supported on this device.")
      return
    }
    val advertisedName = prefs.bleAdvertisedName ?: BleHidSpec.DEVICE_NAME
    val resuming = bleSession && bleHid.isRunning()
    var result = if (resuming) {
      bleHid.resumeSession(advertisedName)
    } else {
      if (bleSession) bleSession = false
      bleHid.start(advertisedName)
    }
    // A bonded host can keep the stack busy while the previous link tears
    // down, delaying the first onServiceAdded past the registration timeout.
    // The first start cleans up its server; retry once so the user does not
    // have to tap Arm a second time.
    if (!result.success && !resuming &&
      (result.message.startsWith("Could not add") ||
        result.message.contains("GATT registration"))
    ) {
      log.log("ble", "Retrying Bluetooth LE registration after: ${result.message}")
      try {
        Thread.sleep(500)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
      }
      result = bleHid.start(advertisedName)
    }
    if (!result.success) {
      setError(result.message)
      return
    }
    bleSession = true
    bleDetached = false
    savedBleDetached = false
    prefs.armed = true
    prefs.desiredRole = "ble_hid"
    prefs.activeRoleType = "ble_hid"
    prefs.activeProfileId = profileMap["id"]?.toString() ?: "ble_hid"
    statusRef.updateAndGet { it.copy(usbRestorePhase = null) }
    setState("ACTIVE", prefs.activeProfileId, "Bluetooth LE advertising")
    startForeground("TapDucky Bluetooth LE ready")
    log.log("ble", result.message)
    refreshAndEmitStatus()
  }

  @Synchronized
  private fun deactivateBle() {
    requestExecutionCancellation()
    setExfilReflectionEnabled(false)
    // Release held keys/buttons while the BLE session is still armed; the
    // release path selects the transport from these flags.
    releaseHeldInputBestEffort()
    prefs.armed = false
    // Keep the GATT server and the bonded host's CCCD state alive. A new
    // server instance loses Windows' cached report subscriptions; re-arming
    // this same server keeps the first-pair notification path working.
    bleHid.suspendSession()
    bleDetached = false
    savedBleDetached = false
    prefs.activeProfileId = null
    prefs.activeRoleType = null
    prefs.desiredRole = null
    val next = statusRef.get().copy(
      state = "IDLE",
      desiredArmed = false,
      activeProfileId = null,
      activeRoleType = null,
      message = null,
      keyboardWriterReady = false,
      mouseWriterReady = false,
      deviceConnected = false,
      pcConnected = false,
      gadgetBound = false,
      prepared = false,
      inferredHostOs = null,
      hostOsDetectionAvailable = false,
      hostOsDetecting = false,
      scriptVid = null,
      scriptPid = null,
      scriptAttackMode = null,
      transport = "usb",
      bleAdvertising = false,
      bleConnected = false,
      bleBonded = false,
      bleDeviceName = null,
      bleError = null,
    )
    statusRef.set(next)
    emit(next)
    stopForeground()
    log.log("ble", "Bluetooth LE session disarmed")
  }

  /**
   * Bluetooth LE status does not depend on configfs or a UDC. It reports the
   * advertising/connection state and keeps the USB-specific fields empty.
   */
  private fun emitBleStatus(current: Status): Status {
    hostOsObserver.stop()
    val supported = BleHidServer.isSupported(context)
    val enabled = BleHidServer.isEnabled(context)
    val permitted = BleHidServer.hasPermissions(context)
    val connected = bleHid.isConnected()
    val advertising = bleHid.isAdvertisingOrPending()
    val advertisingError = bleHid.advertisingErrorMessage()
    val next = current.copy(
      rootAvailable = current.rootAvailable || checkRoot(),
      supportAvailable = supported,
      usbRestorePhase = null,
      udcList = emptyList(),
      state = if (prefs.armed) "ACTIVE" else "IDLE",
      activeProfileId = prefs.activeProfileId ?: "ble_hid",
      activeRoleType = "ble_hid",
      message = when {
        !permitted -> "Bluetooth permissions are not granted"
        !enabled -> "Bluetooth is turned off"
        connected -> "Bluetooth LE host connected"
        advertising -> "Bluetooth LE advertising"
        advertisingError != null -> "Bluetooth LE: $advertisingError"
        else -> "Bluetooth LE idle"
      },
      keyboardWriterReady = bleHid.isKeyboardReady(),
      mouseWriterReady = bleHid.isReportReady(BleHidServer.ReportKind.MOUSE),
      deviceConnected = connected,
      pcConnected = connected,
      udcState = null,
      hostConfigurationRequestCount = 0,
      desiredArmed = prefs.armed,
      gadgetBound = false,
      prepared = false,
      inferredHostOs = bleHid.inferredHostOsName(),
      hostOsDetectionAvailable = prefs.armed,
      hostOsDetecting = bleHid.isHostOsDetecting(),
      scriptVid = null,
      scriptPid = null,
      scriptAttackMode = if (bleDetached) 0 else 1,
      scriptConfigurationRequestCount = 0,
      transport = "ble",
      bleSupported = supported,
      bleEnabled = enabled,
      blePermissionGranted = permitted,
      bleAdvertising = advertising,
      bleConnected = connected,
      bleBonded = bleHid.isBonded(),
      bleDeviceName = bleHid.connectedSummary(),
      bleError = advertisingError,
    )
    statusRef.set(next)
    emit(next)
    if (connected && bleHid.isHostOsDetecting()) scheduleBleHostOsRefresh()
    return next
  }

  /**
   * The BLE classifier settles a short time after the host's last GATT write.
   * Re-emit status until it is decisive so the dashboard can show the same
   * inferred host OS line as the USB transport.
   */
  private fun scheduleBleHostOsRefresh() {
    if (bleOsRefreshScheduled) return
    bleOsRefreshScheduled = true
    main.postDelayed({
      bleOsRefreshScheduled = false
      if (bleTransportActive()) refreshAndEmitStatus()
    }, 350L)
  }

  private fun bleTransportActive(): Boolean = bleSession && prefs.armed

  private fun handleBleLedReport(bits: Int) {
    val current = bits and 0x07
    val previous: Int?
    synchronized(bleLedLock) {
      previous = hostLockBits
      hostLockBits = current
      hostLockReadAtMs = System.currentTimeMillis()
      hostLockReplySeen = true
    }
    val packer = bleReflectionPacker
    if (packer != null && previous != null) {
      val changed = previous xor current
      if (changed and 0x01 != 0) packer.addBit(1) // NumLock = 1
      if (changed and 0x02 != 0) packer.addBit(0) // CapsLock = 0
    }
  }

  private fun setArming(message: String?) {
    val current = statusRef.get().withoutScriptUsbInfo()
    val next = current.copy(
      state = "ARMING",
      message = message,
      desiredArmed = true,
      gadgetBound = current.gadgetBound,
      prepared = current.prepared,
    )
    statusRef.set(next)
    emit(next)
  }

  private fun defaultProfile(roleRaw: String?): Configfs.ParsedProfile {
    val role = roleRaw?.trim()?.lowercase(Locale.US)?.takeIf {
      it == "keyboard" || it == "mouse" || it == "composite"
    } ?: "composite"
    val product = when (role) {
      "keyboard" -> "TapDucky Keyboard"
      "mouse" -> "TapDucky Mouse"
      else -> "TapDucky Composite"
    }
    return Configfs.ParsedProfile(
      id = "deferred_${role}_${System.currentTimeMillis()}",
      name = product,
      roleType = role,
      preferredUdc = null,
      manufacturer = "TapDucky",
      product = product,
      serialNumber = "TD-${System.currentTimeMillis()}",
      vendorId = 0x1d6b,
      productId = 0x0104,
      maxPowerMa = 250,
    )
  }

  @Synchronized
  private fun prepareStock(profile: Configfs.ParsedProfile, allowConnected: Boolean = false) {
    if (preparing || !prefs.armed) return
    if (prefs.pendingSeparateGadget) {
      setError("Separate USB recovery is pending. Disarm before preparing again.")
      return
    }
    setArming(null)
    preparing = true
    prepareAttempted = true
    deferredPreparationUdc = null
    try {
      if (!checkRoot()) {
        setError("Root not available (su denied).")
        return
      }
      if (!checkSupport()) {
        setError("USB gadget support not detected (configfs/UDC missing).")
        return
      }

      val inventory = root.exec(Configfs.buildStockInventoryScript(), timeoutSec = 8)
      if (!inventory.ok) {
        setError("Could not read Android's USB gadget layout.")
        return
      }
      val pendingDir = prefs.pendingGadgetDir.takeIf { prefs.pendingSharedGadget }
      val (stockDir, stockUdc, currentUdc) = try {
        StockUsbDiscovery.select(inventory.stdout, profile.preferredUdc, pendingDir, prefs.sharedController)
      } catch (e: IllegalArgumentException) {
        setError(e.message ?: "Could not identify Android's USB gadget.")
        return
      }
      val separate = Configfs.useSeparateGadget(stockUdc) ||
        root.exec(Configfs.buildSeparateControllerProbe(stockUdc), timeoutSec = 3, logOutput = false).ok
      val gadgetDir = if (separate) "gadgetfs_${java.util.UUID.randomUUID().toString().replace("-", "")}" else stockDir
      val originalUdc = prefs.originalStockUdc.takeIf { pendingDir != null } ?: currentUdc
      val stockLayout = prefs.originalStockLayout.takeIf { pendingDir != null } ?: run {
        val preflightMarker = usbDataMarker.path.takeIf { !separate && allowConnected && pendingDir == null }
        val snapshot = root.exec(
          Configfs.buildStockUsbTransaction(stockUdc, Configfs.buildReadStockLayoutScript(stockDir, preflightMarker)),
          timeoutSec = 8,
        )
        if (preflightMarker != null && snapshot.exitCode in setOf(Configfs.HOST_ATTACHED_REFUSED, Configfs.SETUP_NOT_STARTED)) {
          prefs.armed = false
          desiredProfile = null
          val message = "Connected arming is unavailable. USB setup was not started."
          setState("IDLE", null, message)
          log.log("usb", "Connected USB preflight refused: ${snapshot.stderr.trim()}")
          return
        }
        if (!snapshot.ok || !snapshot.stdout.startsWith("mode=") ||
          snapshot.stdout.lineSequence().none { it == "UDC=$currentUdc" }
        ) {
          setError("Could not save Android's current USB layout.")
          return
        }
        snapshot.stdout.trimEnd('\n')
      }
      log.log("usb", "Preparing HID interfaces on ${if (separate) "separate" else "stock"} gadget $gadgetDir")
      val saved = if (separate) {
        prefs.setSeparateGadgetDir(gadgetDir, stockDir, profile.id, stockUdc, stockLayout)
      } else {
        prefs.setSharedGadgetDir(stockDir, profile.id, stockUdc, originalUdc, stockLayout)
      }
      if (!saved) {
        setError("Could not save USB preparation state.")
        return
      }
      val operation = if (separate) {
        Configfs.buildSeparateSetupScript(profile, gadgetDir, stockDir, stockUdc)
      } else Configfs.buildAttachToStockScript(
        profile, stockDir, stockUdc, currentUdc, usbDataMarker.path.takeIf { allowConnected },
      )
      val r = changeStockUsb(stockUdc, operation)
      if (!separate && pendingDir == null && r.exitCode == Configfs.STOCK_BINDING_CHANGED) {
        prefs.clearSessionArtifacts()
      }
      if (!separate && (r.exitCode == Configfs.HOST_ATTACHED_REFUSED || r.exitCode == Configfs.SETUP_NOT_STARTED)) {
        deferredPreparationUdc = stockUdc
        setArming("USB interface setup will start after you unplug the cable.")
        val detail = r.stderr.trim()
        log.log("usb", "USB preparation deferred: $detail")
        if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
          Log.d("TapDuckyUsb", "USB preparation deferred (exit=${r.exitCode}): ${detail.take(256)}")
        }
        return
      }
      if (r.exitCode == Configfs.USB_DATA_RESTORE_FAILED) {
        setError("Android did not resume USB data. Reopen TapDucky to retry restoring it.")
        return
      }
      if (!r.ok) {
        val detail = r.stderr.trim().ifEmpty { r.stdout.trim() }
        setError("USB preparation failed (exit=${r.exitCode}). $detail")
        return
      }

      val firstHid = resolveHidDevice(r.stdout, "hid.usb0")
      val role = profile.roleType.lowercase(Locale.US)
      val kbdDev = firstHid.takeUnless { role == "mouse" }
      val mouseDev = when (role) {
        "mouse" -> firstHid
        "keyboard" -> null
        else -> resolveHidDevice(r.stdout, "hid.usb1")
      }
      val mediaDev = when (role) {
        "keyboard" -> null
        else -> mouseDev
      }

      val probe = probeSavedSession(gadgetDir) as? SessionProbe.Bound
      if (probe == null || !probe.devicesReady || probe.role != role ||
        probe.keyboard != kbdDev || probe.mouse != mouseDev || probe.media != mediaDev
      ) {
        setError("USB preparation could not be verified. Disarm to restore the original USB configuration.")
        return
      }
      separateSessionReady = separate
      prefs.setActive(profile.id, profile.roleType, gadgetDir, probe.keyboard, probe.mouse, probe.media)
      prefs.preparedVersion = PREPARED_LAYOUT_VERSION
      refreshAndEmitStatus()
      startForeground("TapDucky USB ready")
      log.log("gadget", "Prepared HID profile ${profile.id} (${profile.roleType})")
    } finally {
      preparing = false
      if (prefs.pendingSeparateGadget && !separateSessionReady) {
        val setupError = statusRef.get().message
        prefs.armed = false
        desiredProfile = null
        deferredPreparationUdc = null
        restoreAttempted = true
        restoreDeferred = false
        restoreStockUsb()
        if (!prefs.pendingSeparateGadget && setupError != null) {
          setState("IDLE", null, setupError)
        }
      }
    }
  }

  private fun prepareFromPoll() {
    if (preparing || !prefs.armed) return
    if (statusRef.get().gadgetBound) return
    val profile = desiredProfile ?: defaultProfile(prefs.desiredRole)
    desiredProfile = profile
    log.log("usb", "Preparing the armed USB session")
    prepareStock(profile)
  }

  private fun resolveHidDevice(stdout: String, function: String): String? {
    val dev = stdout.lineSequence()
      .firstOrNull { it.startsWith("$function=") }
      ?.substringAfter('=')?.trim()
    return hidDevicePath(dev)
  }

  private fun hidDevicePath(dev: String?): String? =
    dev?.takeIf { it.matches(Regex("[0-9]+:[0-9]+")) }
      ?.substringAfter(':')?.toIntOrNull()?.let { "/dev/hidg$it" }

  fun retryOpenHidWriters() {
    refreshAndEmitStatus()
  }

  @Synchronized
  fun deactivate() {
    if (bleSession) {
      deactivateBle()
      return
    }
    val wasDetached = attackModeDetached || prefs.attackModeDetached
    // Capture the controller before restoreStockUsb() clears session artifacts.
    val detachedGadgetDir = prefs.pendingGadgetDir ?: prefs.activeGadgetDir
    val detachedUdc = prefs.sharedController ?: prefs.originalStockUdc ?: ""
    prefs.armed = false
    requestExecutionCancellation()
    val current = statusRef.get()
    val restoring = pendingUsbRecovery
    val next = current.copy(
      desiredArmed = false,
      keyboardWriterReady = false,
      mouseWriterReady = false,
      inferredHostOs = null,
      hostOsDetectionAvailable = false,
      hostOsDetecting = false,
      state = if (restoring) "RESTORING" else "IDLE",
      message = if (restoring) "Restoring the original USB configuration…" else null,
      usbRestorePhase = if (restoring) UsbRestorePhase.RESTORING else current.usbRestorePhase,
    )
    statusRef.set(next)
    emit(next)
    setExfilReflectionEnabled(false)
    releaseHeldInputBestEffort()
    val spoofedIdentity = attackModeIdentity
    val persistedBaseline = if (prefs.attackModeSpoofActive) {
      parseAttackModeIdentityJson(prefs.attackModeSpoofBaseline)
    } else {
      null
    }
    val restoreBaseline = attackModeBaseline ?: persistedBaseline
    val spoofed = spoofedIdentity != null || prefs.attackModeSpoofActive
    if (attackModeStorage || prefs.storageLunAttached) {
      // Detaching the LUN needs the gadget unbound. When an identity was
      // spoofed as well, restore the baseline in the same re-enumeration.
      val result = if (detachedGadgetDir != null) {
        root.exec(
          if (spoofed && restoreBaseline != null) {
            buildAttackModeIdentityUsbScript(
              detachedGadgetDir,
              detachedUdc,
              restoreBaseline,
              storage = false,
              storageImage = STORAGE_WORK_IMAGE,
            )
          } else {
            buildAttackModeStorageScript(
              detachedGadgetDir,
              detachedUdc,
              storage = false,
              storageImage = STORAGE_WORK_IMAGE,
            )
          },
          timeoutSec = 30,
        )
      } else {
        null
      }
      if (result?.ok == true || result?.stdout?.contains("reenumerated:") == true) {
        attackModeStorage = false
        attackModeIdentity = null
        prefs.setStorageLunAttached(false)
        prefs.setAttackModeSpoof(false, null)
        syncStorageWorkImage()
      } else {
        log.logError(
          "attackmode",
          "Could not detach the storage LUN: ${result?.stderr?.trim().orEmpty()}",
        )
      }
    } else if (spoofed) {
      // restoreStockUsb() does not rewrite device descriptors, so put the
      // session baseline back before Android's stock gadget is restored.
      if (restoreBaseline != null) {
        if (writeAttackModeBaseline(restoreBaseline, detachedGadgetDir, detachedUdc)) {
          prefs.setAttackModeSpoof(false, null)
        }
      } else {
        log.logError("attackmode", "Persisted identity baseline is unreadable; clearing it")
        prefs.setAttackModeSpoof(false, null)
      }
      attackModeIdentity = null
    }
    try {
      restoreStockUsb()
    } finally {
      hostOsObserver.stop()
    }
    if (wasDetached) {
      // Disarming must not leave the phone's USB port dead after ATTACKMODE OFF.
      attackModeDetached = !reattachAttackModeUsb(detachedGadgetDir, detachedUdc)
      prefs.setAttackModeDetached(attackModeDetached)
    }
    attackModeBaseline = null
    savedAttackModeIdentity = null
    savedAttackModeDetached = false
    savedAttackModeStorage = false
  }

  private fun changeStockUsb(udc: String, operation: String): RootShell.ExecResult = root.exec(
    Configfs.buildStockUsbTransaction(udc, operation), timeoutSec = 45,
  )

  private fun resumeUsbDataIfNeeded() {
    if (usbDataMarker.exists()) {
      try {
        if (foreignUsbSession() != null) return
      } catch (failure: Throwable) {
        log.logError("usb", failure.message ?: "Could not verify USB session ownership.")
        return
      }
      val result = root.exec(Configfs.buildResumeUsbDataScript(usbDataMarker.path), timeoutSec = 15)
      if (!result.ok) log.logError("usb", "Could not resume Android USB data: ${result.stderr.trim()}")
    }
  }

  private fun restoreStockUsb() {
    val dir = prefs.pendingGadgetDir?.takeIf { pendingUsbRecovery } ?: return
    if (prefs.armed) return
    if (foreignUsbSession() != null) {
      val next = readPhysicalStatus(statusRef.get())
      statusRef.set(next)
      emit(next)
      return
    }
    startupSeparateRecovery = false
    statusRef.updateAndGet(Status::withoutScriptUsbInfo)
    updateUsbRestorePhase(UsbRestorePhase.RESTORING, "Restoring the original USB configuration…")
    restoreAttempted = true
    restoreDeferred = false
    val udc = prefs.sharedController ?: readActiveUdcName() ?: readAnyUdcName()
    val layout = prefs.originalStockLayout
    val separate = prefs.pendingSeparateGadget
    val stockDir = if (separate) prefs.separateStockDir else dir
    if (separate && (stockDir == null || layout == null || udc == null)) {
      updateUsbRestorePhase(UsbRestorePhase.FAILED, "Separate USB recovery metadata is incomplete.")
      return
    }
    val result = udc?.let {
      val original = prefs.originalStockUdc ?: it
      val originalConfig = layout?.lineSequence()?.firstOrNull { it.startsWith("sys.usb.config=") }?.substringAfter('=')?.takeIf { it.isNotEmpty() }
      val operation = if (separate) Configfs.buildSeparateRestoreScript(dir, stockDir!!, it, originalConfig)
        else Configfs.buildRestoreStockScript(dir, original, usbDataMarker.path)
      val restored = changeStockUsb(it, operation)
      if (restored.ok && layout != null) {
        updateUsbRestorePhase(UsbRestorePhase.VERIFYING, "Verifying original USB settings…")
        changeStockUsb(udc, Configfs.buildVerifyStockLayoutScript(stockDir!!, layout, usbDataMarker.path))
      } else {
        restored
      }
    }
    if (result?.ok == true) {
      // The restored stock configuration has retired TapDucky's HID interfaces.
      keyboardMayBeHeld = false
      mouseButtonsMayBeHeld = false
      prefs.clearSessionArtifacts()
      separateSessionReady = false
      stopForeground()
      updateUsbRestorePhase(
        if (layout != null) UsbRestorePhase.VERIFIED else UsbRestorePhase.FINISHED,
        null,
      )
      log.log("usb", "Restored the original stock USB configuration")
    } else {
      restoreDeferred = (!separate && result == null) || result?.exitCode == Configfs.HOST_ATTACHED_REFUSED
      val waitingForUnplug = result?.exitCode == Configfs.HOST_ATTACHED_REFUSED
      val detail = when {
        waitingForUnplug -> "USB restoration will finish after you unplug the cable."
        result == null -> "Android could not find the USB controller to restore."
        else -> "USB restoration incomplete (exit=${result.exitCode}). ${result.stderr.trim()}"
      }
      updateUsbRestorePhase(
        if (waitingForUnplug) UsbRestorePhase.WAITING_FOR_UNPLUG else UsbRestorePhase.FAILED,
        detail,
      )
      log.logError("usb", detail)
    }
    refreshAndEmitStatus()
  }

  private fun updateUsbRestorePhase(phase: UsbRestorePhase, message: String?) {
    val next = statusRef.updateAndGet {
      it.copy(
        state = if (pendingUsbRecovery) "RESTORING" else "IDLE",
        desiredArmed = prefs.armed,
        usbRestorePhase = phase,
        activeProfileId = null,
        message = message,
      )
    }
    emit(next)
  }

  fun panicStop(executionId: String? = null): Boolean {
    // Emergency brake for reports only. It must never touch the UDC or the
    // stock USB configuration; the session stays armed until the user disarms.
    requestExecutionCancellation(executionId)
    log.log("usb", "Panic stop requested")
    return synchronized(this) {
      val anotherRunIsActive = executionId != null && synchronized(executionLock) {
        activeExecutionId?.let { it != executionId } == true
      }
      !anotherRunIsActive && releaseHeldInputBestEffort()
    }
  }

  private fun readActiveUdcName(): String? {
    val dir = prefs.activeGadgetDir ?: prefs.pendingGadgetDir ?: return null
    if (!dir.matches(Regex("[A-Za-z0-9._-]+"))) return null
    for (base in listOf("/config/usb_gadget", "/sys/kernel/config/usb_gadget")) {
      val name = root.exec(
        "cat $base/$dir/UDC 2>/dev/null || true",
        timeoutSec = 3,
      ).stdout.lineSequence().firstOrNull()?.trim()?.trim('\r') ?: continue
      if (name.isNotBlank() && udcNameRegex.matches(name)) return name
    }
    return null
  }

  private fun readAnyUdcName(): String? {
    val prop = root.exec("getprop sys.usb.controller 2>/dev/null || true", timeoutSec = 3)
      .stdout.lineSequence().firstOrNull()?.trim()?.trim('\r')
    val list = root.exec("ls -1 /sys/class/udc 2>/dev/null || true", timeoutSec = 3).stdout
    val controllers = list.lineSequence()
      .map { it.trim().trim('\r') }
      .filter { udcNameRegex.matches(it) && !it.startsWith("dummy_udc") }
      .toList()
    return controllers.firstOrNull { it == prop } ?: controllers.firstOrNull()
  }

  /**
   * null means "cannot prove the host is detached". Callers must treat null
   * as unsafe and avoid touching the UDC or USB properties.
   */
  private fun hostAttachedNow(udcState: String? = pollUdcState()): Boolean? {
    val usb = context.registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE"))
    if (usb?.getBooleanExtra("connected", false) == true) return true
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    if ((battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) and
      BatteryManager.BATTERY_PLUGGED_USB != 0
    ) return true
    return udcState?.let { it != "not attached" }
  }

  fun testMouseMove(dx: Int, dy: Int, wheel: Int, buttons: Int) {
    sendMouseReport(buttons, dx, dy, wheel)
    log.log("test", "Mouse report dx=$dx dy=$dy wheel=$wheel buttons=$buttons")
  }

  private fun bleReportUnavailable(): HidWriteException {
    return if (bleHid.isConnected()) {
      HidWriteException("BLE_REPORTS_NOT_READY", "Bluetooth LE host has not enabled reports")
    } else {
      HidWriteException("BLE_NOT_CONNECTED", "Bluetooth LE host is not connected")
    }
  }

  internal fun sendMouseReport(buttons: Int, dx: Int, dy: Int, wheel: Int) {
    requireReportsAllowed()
    if (bleTransportActive()) {
      if (!bleHid.waitForReportReady(BleHidServer.ReportKind.MOUSE, hidActiveGraceMs)) {
        throw bleReportUnavailable()
      }
      if (!bleHid.sendMouse(buttons, dx, dy, wheel)) {
        throw HidWriteException("BLE_WRITE_FAILED", "Could not send the Bluetooth LE mouse report")
      }
      mouseButtonsMayBeHeld = buttons != 0
      return
    }
    val path = prefs.activeMouseDev ?: throw IllegalStateException("Mouse HID device not available")
    val report = byteArrayOf(
      0x01,
      (buttons and 0xFF).toByte(),
      (dx.coerceIn(-127, 127) and 0xFF).toByte(),
      (dy.coerceIn(-127, 127) and 0xFF).toByte(),
      (wheel.coerceIn(-127, 127) and 0xFF).toByte(),
    )
    writeMouseReport(path, report)
  }

  fun testKeyboardKey(keyLabel: String) {
    requireReportsAllowed()
    val trimmed = keyLabel.trimEnd('\r')
    if (trimmed.isEmpty()) return
    val code = HidSpec.keyCodeFor(trimmed)
    if (bleTransportActive()) {
      if (code != null) {
        writeKeyboardTapWithMods(0, code)
        log.log("test", "Keyboard key=$trimmed code=0x${Integer.toHexString(code)} over Bluetooth LE")
      } else {
        typeString(trimmed)
        log.log("test", "Keyboard test sent over Bluetooth LE (${trimmed.length} chars)")
      }
      return
    }
    val path = prefs.activeKeyboardDev ?: throw IllegalStateException("Keyboard HID device not available")
    if (code != null) {
      writeKeyboardTap(path, mods = 0x00, key = code)
      log.log("test", "Keyboard key=$trimmed code=0x${Integer.toHexString(code)}")
      return
    }
    typeText(path, trimmed)
    log.log("test", "Keyboard test sent (${trimmed.length} chars)")
  }

  fun typeString(
    text: String,
    delayMs: Int = 0,
    extraModifiers: Int = 0,
    extraKeys: List<Int> = emptyList(),
    shouldCancel: (() -> Boolean)? = null,
  ) {
    requireReportsAllowed()
    if (bleTransportActive()) {
      if (!bleHid.waitForReportReady(BleHidServer.ReportKind.KEYBOARD, hidActiveGraceMs)) {
        throw bleReportUnavailable()
      }
      typeTextBle(text, delayMs, extraModifiers, extraKeys, shouldCancel)
      log.log("type", "String sent over Bluetooth LE (len=${text.length}, delay=${delayMs}ms per char)")
      return
    }
    val path = prefs.activeKeyboardDev ?: throw IllegalStateException("Keyboard HID device not available")
    if (delayMs > 0 || jitterEnabledNow()) {
      typeTextWithDelay(path, text, delayMs, extraModifiers, extraKeys, shouldCancel)
    } else {
      typeText(path, text, extraModifiers, extraKeys, shouldCancel)
    }
    log.log("type", "String sent (len=${text.length}, delay=${delayMs}ms per char)")
  }

  /**
   * BLE strings are sent report by report: the connection interval and host
   * report processing are slower than a raw USB HID write, so each press and
   * release is paced instead of being batched into one kernel write.
   */
  private fun typeTextBle(
    text: String,
    delayMs: Int,
    extraModifiers: Int,
    extraKeys: List<Int>,
    shouldCancel: (() -> Boolean)?,
  ) {
    for (ch in text) {
      if (shouldCancel?.invoke() == true) return
      val stroke = keyboardMapper.getStrokeForChar(ch)
      if (stroke != null) {
        val reports = ArrayList<ByteArray>(5)
        reports.add(keyboardReport(extraModifiers, extraKeys))
        addStrokeReports(reports, stroke, extraModifiers, extraKeys)
        sendBleKeyboardReports(reports)
      } else {
        typeBleFallback(ch, extraModifiers, extraKeys, shouldCancel)
      }
      val waitMs = jitteredDelayMs(delayMs)
      if (waitMs > 0 && !sleepCancellable(waitMs.toLong(), shouldCancel)) return
    }
  }

  private fun typeBleFallback(
    ch: Char,
    extraModifiers: Int,
    extraKeys: List<Int>,
    shouldCancel: (() -> Boolean)?,
  ) {
    if (shouldCancel?.invoke() == true) return
    val composed = ArrayList<KeyStroke>(2)
    if (addComposedUnicodeStrokes(ch, composed)) {
      val reports = ArrayList<ByteArray>(1 + composed.size * 4)
      reports.add(keyboardReport(extraModifiers, extraKeys))
      for (stroke in composed) addStrokeReports(reports, stroke, extraModifiers, extraKeys)
      sendBleKeyboardReports(reports)
      return
    }
    when (unicodeFallbackMode) {
      "skip" -> return
      "warn" -> {
        val label = if (ch.code in 32..126) ch.toString() else "U+${ch.code.toString(16)}"
        log.log("kbd", "Skipping unsupported char: $label")
      }
      "ascii" -> {
        val ascii = transliterateToAscii(ch)
        val out = if (ascii.isEmpty()) "?" else ascii
        for (c in out) {
          if (shouldCancel?.invoke() == true) return
          val stroke = keyboardMapper.getStrokeForChar(c) ?: continue
          val reports = ArrayList<ByteArray>(5)
          reports.add(keyboardReport(extraModifiers, extraKeys))
          addStrokeReports(reports, stroke, extraModifiers, extraKeys)
          sendBleKeyboardReports(reports)
        }
      }
    }
  }

  private fun sendBleKeyboardReports(
    reports: List<ByteArray>,
    requestedHoldUs: Int = DEFAULT_KEY_HOLD_US,
  ) {
    if (reports.isEmpty()) return
    val delaysUs = keyboardTiming.delaysFor(reports.size, requestedHoldUs)
    for ((index, report) in reports.withIndex()) {
      if (!bleHid.sendKeyboardReport(report)) {
        throw HidWriteException("BLE_WRITE_FAILED", "Could not send the Bluetooth LE keyboard report")
      }
      if (index != reports.lastIndex) {
        val delayUs = delaysUs.getOrNull(index) ?: 0
        val gapMs = maxOf(BLE_MIN_REPORT_GAP_MS, delayUs.toLong() / 1000)
        if (!sleepCancellable(gapMs, null)) return
      }
    }
    keyboardMayBeHeld = reports.last().any { it != 0.toByte() }
  }

  private fun typeTextWithDelay(
    path: String,
    text: String,
    delayMs: Int,
    extraModifiers: Int,
    extraKeys: List<Int>,
    shouldCancel: (() -> Boolean)?,
  ) {
    val timing = keyboardTiming
    for (ch in text) {
      if (shouldCancel?.invoke() == true) return
      val waitMs = jitteredDelayMs(delayMs)
      val stroke = keyboardMapper.getStrokeForChar(ch)
      if (stroke != null) {
        val reports = ArrayList<ByteArray>(5)
        reports.add(keyboardReport(extraModifiers, extraKeys))
        addStrokeReports(reports, stroke, extraModifiers, extraKeys)
        writeKeyboardReportsWithDelays(
          path,
          reports = reports,
          delaysUs = timing.delaysFor(reports.size)
        )
        if (waitMs > 0 && !sleepCancellable(waitMs.toLong(), shouldCancel)) return
      } else {
        handleUnsupportedChar(
          path,
          ch,
          waitMs,
          withPerCharDelay = true,
          extraModifiers = extraModifiers,
          extraKeys = extraKeys,
          shouldCancel = shouldCancel,
        )
      }
    }
  }

  fun writeKeyboardTapWithMods(
    mods: Int,
    key: Int,
    heldModifiers: Int = 0,
    extraKeys: List<Int> = emptyList(),
  ) {
    requireReportsAllowed()
    if (bleTransportActive()) {
      if (!bleHid.waitForReportReady(BleHidServer.ReportKind.KEYBOARD, hidActiveGraceMs)) {
        throw bleReportUnavailable()
      }
      val baseline = keyboardReport(heldModifiers, extraKeys)
      val down = keyboardPressReport(mods, key, extraKeys)
      sendBleKeyboardReports(listOf(baseline, down, baseline))
      log.log("test", "Keyboard mods=0x${Integer.toHexString(mods)} key=0x${Integer.toHexString(key)} over Bluetooth LE")
      return
    }
    val path = prefs.activeKeyboardDev ?: throw IllegalStateException("Keyboard HID device not available")
    writeKeyboardTap(
      path,
      mods = mods,
      key = key,
      heldModifiers = heldModifiers,
      extraKeys = extraKeys,
    )
    log.log("test", "Keyboard mods=0x${Integer.toHexString(mods)} key=0x${Integer.toHexString(key)}")
  }

  fun testCtrlAltDel() {
    requireReportsAllowed()
    val mods = 0x01 or 0x04
    val del = HidSpec.keyCodeFor("DELETE") ?: 0x4C
    if (bleTransportActive()) {
      writeKeyboardTapWithMods(mods, del)
      log.log("test", "Ctrl+Alt+Del sent over Bluetooth LE")
      return
    }
    val path = prefs.activeKeyboardDev ?: throw IllegalStateException("Keyboard HID device not available")
    writeKeyboardTap(path, mods = mods, key = del, requestedHoldUs = 12000)
    log.log("test", "Ctrl+Alt+Del sent")
  }

  fun sendMediaKey(code: String): Boolean {
    val usage = mediaUsage(code) ?: return false
    if (bleTransportActive()) {
      if (!bleHid.waitForReportReady(BleHidServer.ReportKind.CONSUMER, hidActiveGraceMs)) return false
      if (!bleHid.sendConsumer(usage)) return false
      Thread.sleep(BLE_MEDIA_PRESS_MS)
      if (!bleHid.sendConsumer(0)) return false
      log.log("media", "Media key $code sent over Bluetooth LE (usage=0x${Integer.toHexString(usage)})")
      return true
    }
    if (!prefs.armed || !statusRef.get().gadgetBound) return false
    if (!waitForActive(hidActiveGraceMs)) return false
    val path = prefs.activeMediaDev ?: return false
    val press = byteArrayOf(
      0x02,
      (usage and 0xFF).toByte(),
      ((usage shr 8) and 0xFF).toByte(),
    )
    val release = byteArrayOf(0x02, 0x00, 0x00)
    if (!writeHidReport(path, press)) return false
    Thread.sleep(25)
    if (!writeHidReport(path, release)) return false
    log.log("media", "Media key $code sent (usage=0x${Integer.toHexString(usage)})")
    return true
  }

  /**
   * Write one consumer-control report without an automatic release. Used by
   * GLOBE, which holds the Fn/Globe key while tapping a keyboard key.
   */
  fun writeConsumerReport(usage: Int): Boolean {
    if (bleTransportActive()) {
      if (!prefs.armed) return false
      if (!bleHid.waitForReportReady(BleHidServer.ReportKind.CONSUMER, hidActiveGraceMs)) return false
      return bleHid.sendConsumer(usage and 0x3FF)
    }
    if (!prefs.armed || !statusRef.get().gadgetBound) return false
    if (!waitForActive(hidActiveGraceMs)) return false
    val path = prefs.activeMediaDev ?: return false
    val value = usage and 0x3FF
    val report = byteArrayOf(
      0x02,
      (value and 0xFF).toByte(),
      ((value shr 8) and 0xFF).toByte(),
    )
    return writeHidReport(path, report)
  }

  /**
   * Read the latest host keyboard LED report. The gadget is configured with
   * `no_out_endpoint=1`, so the kernel f_hid SET_REPORT path stores the last
   * LED report and returns it to a userspace read of /dev/hidgN.
   *
   * Cached briefly because expressions may read the lock variables in a
   * tight loop. `force` is used by waits and by SAVE/RESTORE.
   */
  internal fun scriptLockBits(force: Boolean = false): Int? {
    if (bleTransportActive()) {
      synchronized(bleLedLock) { return hostLockBits }
    }
    val now = System.currentTimeMillis()
    if (!force && hostLockBits != null && now - hostLockReadAtMs < 100) return hostLockBits
    synchronized(lockReadLock) {
      val lockedNow = System.currentTimeMillis()
      if (!force && hostLockBits != null && lockedNow - hostLockReadAtMs < 100) return hostLockBits
      hostLockReadAtMs = lockedNow
      if (!prefs.armed || !statusRef.get().gadgetBound) return hostLockBits
      // While reflection is active its reader owns the HID OUT endpoint;
      // reading here would consume reflected data bits.
      if (exfilReflectionProcess != null) return hostLockBits
      val path = prefs.activeKeyboardDev ?: return hostLockBits
      val script = "timeout 0.3 dd if=${shQuote(path)} bs=1 count=1 2>/dev/null | od -An -tu1"
      val result = root.exec(script, timeoutSec = 2)
      val value = result.stdout.trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
      if (result.ok && value != null) {
        hostLockBits = value and 0x07
        hostLockReplySeen = true
      }
      return hostLockBits
    }
  }

  fun saveHostLockState() {
    savedHostLockBits = scriptLockBits(force = true)
    hostLockReplySeen = false
  }

  /**
   * DuckyScript EXFIL appends the 16-bit value as two little-endian bytes.
   * The file lives in app-private storage (no USB mass-storage transport).
   */
  fun appendExfil(value: Int) {
    val file = File(context.filesDir, "loot.bin")
    try {
      synchronized(exfilFileLock) {
        file.appendBytes(
          byteArrayOf(
            (value and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
          ),
        )
      }
      log.log("exfil", "Appended $value to ${file.absolutePath}")
    } catch (e: Exception) {
      log.logError("exfil", "Could not append to loot.bin: ${e.message}")
    }
  }

  /**
   * Enable or disable keystroke reflection. While enabled, a root reader owns
   * the keyboard HID OUT endpoint: NumLock changes are stored as 1 bits,
   * CapsLock changes as 0 bits, packed MSB-first into loot.bin to match the
   * reference encoders. ScrollLock terminates the transmission and is not data.
   */
  internal fun setExfilReflectionEnabled(enabled: Boolean): Boolean {
    if (bleTransportActive()) {
      synchronized(exfilReflectionLock) {
        if (enabled) {
          if (bleReflectionPacker == null) {
            bleReflectionPacker = ReflectionBitPacker(::appendReflectionByte)
          }
          log.log("exfil", "Keystroke reflection enabled over Bluetooth LE")
        } else {
          val packer = bleReflectionPacker
          bleReflectionPacker = null
          val pending = packer?.pendingBits() ?: 0
          if (pending > 0) {
            log.log("exfil", "Reflection ended with $pending pending bits dropped")
          }
          log.log("exfil", "Keystroke reflection disabled")
        }
        return true
      }
    }
    synchronized(exfilReflectionLock) {
      return if (enabled) {
        startExfilReflectionLocked()
      } else {
        stopExfilReflectionLocked()
        true
      }
    }
  }

  private fun startExfilReflectionLocked(): Boolean {
    if (exfilReflectionProcess != null) return true
    val stoppingThread = exfilReflectionThread
    if (stoppingThread?.isAlive == true) {
      try {
        stoppingThread.join(500)
      } catch (_: Throwable) {
      }
      if (exfilReflectionThread?.isAlive == true) {
        log.logError("exfil", "Keystroke reflection is still stopping")
        return false
      }
    }
    if (!prefs.armed) {
      log.logError("exfil", "Keystroke reflection requires an armed session")
      return false
    }
    val path = prefs.activeKeyboardDev
    if (path == null || !path.matches(Regex("/dev/hidg[0-9]+"))) {
      log.logError("exfil", "No HID OUT device is available for keystroke reflection")
      return false
    }
    val baseline = scriptLockBits(force = true)
    if (baseline == null) {
      log.log("exfil", "No lock baseline yet; the first reflected toggle will be discarded")
    }
    val packer = ReflectionBitPacker(::appendReflectionByte)
    val appPid = android.os.Process.myPid()
    val script = """
      APP=$appPid
      S=/data/local/tmp/tapducky-reflection.stop
      rm -f ${'$'}S
      while [ -d "/proc/${'$'}APP" ] && [ ! -f "${'$'}S" ]; do
        timeout 0.2 dd if='$path' bs=1 count=1 2>/dev/null
      done
      rm -f "${'$'}S"
    """.trimIndent()
    val process = try {
      ProcessBuilder("su", "-c", script)
        .redirectError(File("/dev/null"))
        .start()
    } catch (t: Throwable) {
      log.logError("exfil", "Could not start keystroke reflection: ${t.message}")
      return false
    }
    exfilReflectionProcess = process
    exfilReflectionPacker = packer
    var previous = baseline
    val thread = Thread {
      try {
        val input = process.inputStream
        val buffer = ByteArray(32)
        while (true) {
          val n = input.read(buffer)
          if (n < 0) break
          for (i in 0 until n) {
            val current = buffer[i].toInt() and 0x07
            synchronized(lockReadLock) {
              hostLockBits = current
              hostLockReadAtMs = System.currentTimeMillis()
              hostLockReplySeen = true
            }
            val prev = previous
            previous = current
            if (prev == null) continue
            val changed = prev xor current
            if (changed and 0x01 != 0) packer.addBit(1) // NumLock = 1
            if (changed and 0x02 != 0) packer.addBit(0) // CapsLock = 0
          }
        }
      } catch (_: Throwable) {
      } finally {
        // Clear only the state owned by this reader. stop() detaches the
        // process while waiting for this thread, so a late exit must still
        // clear its own thread reference.
        if (exfilReflectionProcess === process) exfilReflectionProcess = null
        if (exfilReflectionPacker === packer) exfilReflectionPacker = null
        if (exfilReflectionThread === Thread.currentThread()) {
          exfilReflectionThread = null
        }
        val pending = packer.pendingBits()
        if (pending > 0) {
          log.log("exfil", "Reflection ended with $pending pending bits dropped")
        }
      }
    }.apply {
      isDaemon = true
      name = "exfil-reflection"
      start()
    }
    exfilReflectionThread = thread
    log.log("exfil", "Keystroke reflection enabled on $path")
    return true
  }

  private fun stopExfilReflectionLocked() {
    val process = exfilReflectionProcess ?: return
    val thread = exfilReflectionThread
    exfilReflectionProcess = null
    exfilReflectionPacker = null
    try {
      root.exec("touch /data/local/tmp/tapducky-reflection.stop", timeoutSec = 3, logOutput = false)
    } catch (_: Throwable) {
    }
    try {
      process.destroy()
    } catch (_: Throwable) {
    }
    try {
      thread?.join(500)
    } catch (_: Throwable) {
    }
    // Keep the thread visible until it has stopped so clearLoot cannot race
    // a final reflected byte into a freshly deleted file. A timed-out join
    // leaves the reference for the reader's own finally block.
    if (exfilReflectionThread === thread && thread?.isAlive != true) {
      exfilReflectionThread = null
    }
    log.log("exfil", "Keystroke reflection disabled")
  }

  private fun appendReflectionByte(byte: Byte) {
    val file = File(context.filesDir, "loot.bin")
    try {
      synchronized(exfilFileLock) { file.appendBytes(byteArrayOf(byte)) }
      log.log("exfil", "Reflected byte 0x${Integer.toHexString(byte.toInt() and 0xFF)}")
    } catch (e: Exception) {
      log.logError("exfil", "Could not append a reflected byte: ${e.message}")
    }
  }

  /**
   * Reconnect the USB data lines after a payload left ATTACKMODE OFF active.
   * Used by session lifecycle recovery, where the payload is not running and
   * cannot issue ATTACKMODE HID itself.
   */
  @Synchronized
  private fun reattachAttackModeUsb(
    gadgetDir: String? = prefs.pendingGadgetDir ?: prefs.activeGadgetDir,
    udc: String = prefs.sharedController ?: prefs.originalStockUdc ?: "",
  ): Boolean {
    if (gadgetDir != null && !gadgetDir.matches(Regex("[A-Za-z0-9._-]+"))) return false
    if (udc.isNotEmpty() && !udc.matches(Regex("[A-Za-z0-9._-]+"))) return false
    if (gadgetDir == null && udc.isEmpty()) return false
    val result = root.exec(
      buildAttackModeUsbScript(detached = false, gadgetDir = gadgetDir ?: "", udcHint = udc),
      timeoutSec = 10,
    )
    return if (result.ok) {
      log.log("attackmode", "USB data lines reconnected")
      true
    } else {
      log.logError("attackmode", "Could not reconnect the USB gadget: ${result.stderr.trim()}")
      false
    }
  }

  /**
   * Capture the prepared gadget's identity as this session's ATTACKMODE
   * baseline. Cached until the session is disarmed or re-armed.
   */
  @Synchronized
  fun attackModeBaselineIdentity(): AttackModeIdentity? {
    attackModeBaseline?.let { return it }
    val gadgetDir = prefs.pendingGadgetDir ?: prefs.activeGadgetDir ?: run {
      log.logError("attackmode", "No TapDucky gadget is prepared")
      return null
    }
    if (!gadgetDir.matches(Regex("[A-Za-z0-9._-]+"))) return null
    val result = root.exec(buildAttackModeIdentityReadScript(gadgetDir), timeoutSec = 8)
    if (!result.ok) {
      log.logError("attackmode", "Could not read the prepared USB identity: ${result.stderr.trim()}")
      return null
    }
    val identity = parseAttackModeIdentitySnapshot(result.stdout)
    if (identity == null) {
      log.logError("attackmode", "The prepared USB identity could not be parsed")
      return null
    }
    attackModeBaseline = identity
    return identity
  }

  /**
   * Write the baseline descriptors without changing the connection state.
   * Used when the session ends while a spoofed identity is still active.
   */
  private fun writeAttackModeBaseline(
    baseline: AttackModeIdentity?,
    gadgetDir: String? = prefs.pendingGadgetDir ?: prefs.activeGadgetDir,
    udc: String = prefs.sharedController ?: prefs.originalStockUdc ?: "",
  ): Boolean {
    if (baseline == null || gadgetDir == null) return false
    if (!gadgetDir.matches(Regex("[A-Za-z0-9._-]+"))) return false
    val result = root.exec(
      buildAttackModeIdentityUsbScript(gadgetDir, udc, baseline, reconnect = false),
      timeoutSec = 20,
    )
    if (!result.ok && !result.stdout.contains("baseline_written")) {
      log.logError("attackmode", "Could not restore the USB baseline identity: ${result.stderr.trim()}")
      return false
    }
    log.log("attackmode", "Restored the USB baseline identity")
    return true
  }

  /**
   * Undo an identity spoof left by a previous process. The session baseline
   * is persisted when a spoof is applied, so a new process can restore the
   * descriptors without re-enumerating the USB connection.
   */
  @Synchronized
  private fun restorePersistedAttackModeState(): Boolean {
    if (!prefs.attackModeSpoofActive) return true
    val baseline = parseAttackModeIdentityJson(prefs.attackModeSpoofBaseline)
    if (baseline == null) {
      log.logError("attackmode", "Persisted identity baseline is unreadable; clearing it")
      prefs.setAttackModeSpoof(false, null)
      return false
    }
    val dir = prefs.pendingGadgetDir ?: prefs.activeGadgetDir
    val udc = prefs.sharedController ?: prefs.originalStockUdc ?: ""
    if (dir == null || !dir.matches(Regex("[A-Za-z0-9._-]+"))) {
      log.logError("attackmode", "No prepared gadget is available to restore the identity")
      return false
    }
    val restored = writeAttackModeBaseline(baseline, dir, udc)
    if (restored) prefs.setAttackModeSpoof(false, null)
    return restored
  }

  /**
   * Apply a resolved ATTACKMODE identity. Every command starts from the
   * session baseline, so an ATTACKMODE without identity operands restores the
   * baseline descriptors. Redundant commands do not re-enumerate the host.
   */
  @Synchronized
  fun applyAttackModeIdentity(identity: AttackModeIdentity, storage: Boolean = false): Boolean {
    if (!prefs.armed) {
      log.logError("attackmode", "Session is not armed")
      return false
    }
    val baseline = attackModeBaselineIdentity() ?: return false
    val gadgetDir = prefs.pendingGadgetDir ?: prefs.activeGadgetDir ?: run {
      log.logError("attackmode", "No TapDucky gadget is prepared")
      return false
    }
    if (!gadgetDir.matches(Regex("[A-Za-z0-9._-]+"))) return false
    val current = attackModeIdentity ?: baseline
    if (!attackModeDetached && identity == current && storage == attackModeStorage) {
      log.log("attackmode", "USB identity is already active")
      return true
    }
    val image = File(context.filesDir, STORAGE_IMAGE_NAME)
    if (storage) {
      // Keep ensure/stage atomic with the storage/loot screen's format so a
      // reset cannot tear the image that is about to be handed to the kernel.
      synchronized(storageImageLock) {
        if (!ensureStorageImageOwnership()) {
          log.logError("attackmode", "Could not access the storage image")
          return false
        }
        if (!StorageImage.ensureFat16(image, prefs.storageImageSizeBytes)) {
          log.logError("attackmode", "Could not prepare the storage image")
          return false
        }
        if (!stageStorageWorkImage()) return false
      }
    }
    val udc = prefs.sharedController ?: prefs.originalStockUdc ?: ""
    val result = root.exec(
      buildAttackModeIdentityUsbScript(
        gadgetDir,
        udc,
        identity,
        storage = storage,
        storageImage = if (storage) STORAGE_WORK_IMAGE else "",
      ),
      timeoutSec = 30,
    )
    if (!result.ok && !result.stdout.contains("reenumerated:")) {
      log.logError("attackmode", "Could not apply the USB identity: ${result.stderr.trim()}")
      return false
    }
    attackModeDetached = false
    attackModeStorage = storage
    prefs.setAttackModeDetached(false)
    prefs.setStorageLunAttached(storage)
    if (!storage) syncStorageWorkImage()
    if (identity == baseline) {
      attackModeIdentity = null
      prefs.setAttackModeSpoof(false, null)
    } else {
      attackModeIdentity = identity
      prefs.setAttackModeSpoof(true, baseline.toJsonString())
    }
    val mechanism = result.stdout.trim().lineSequence().lastOrNull().orEmpty()
    log.log(
      "attackmode",
      String.format(
        Locale.US,
        "USB identity applied: VID %04x PID %04x storage=%s (%s)",
        identity.vid,
        identity.pid,
        if (storage) "on" else "off",
        mechanism,
      ),
    )
    refreshAndEmitStatus()
    return true
  }

  /** SAVE_ATTACKMODE: remember the current mode and identity for this session. */
  @Synchronized
  fun saveAttackMode(): Boolean {
    if (bleTransportActive()) {
      savedBleDetached = bleDetached
      log.log("attackmode", "Saved the Bluetooth LE attack mode")
      return true
    }
    val baseline = attackModeBaselineIdentity() ?: return false
    savedAttackModeIdentity = attackModeIdentity ?: baseline
    savedAttackModeDetached = attackModeDetached
    savedAttackModeStorage = attackModeStorage
    log.log("attackmode", "Saved the current USB attack mode")
    return true
  }

  /** RESTORE_ATTACKMODE: reapply the last SAVE_ATTACKMODE state. */
  @Synchronized
  fun restoreAttackMode(): Boolean {
    if (bleTransportActive()) {
      if (!setAttackModeDetached(savedBleDetached)) return false
      log.log("attackmode", "Restored the Bluetooth LE attack mode")
      return true
    }
    if (savedAttackModeIdentity == null) {
      log.logError("attackmode", "No USB attack mode has been saved")
      return false
    }
    if (savedAttackModeDetached) return setAttackModeDetached(true)
    return applyAttackModeIdentity(savedAttackModeIdentity!!, savedAttackModeStorage)
  }

  /**
   * Bind or detach the prepared gadget's USB data lines for DuckyScript
   * ATTACKMODE. OFF disconnects the port without restoring Android's USB
   * configuration; HID reconnects the same prepared gadget. The session stays
   * armed so the payload can continue and reconnect later.
   *
   * This changes the UDC connection while the host is attached, which is
   * exactly what ATTACKMODE requires; the app's normal arming path still
   * refuses to touch an attached UDC.
   */
  @Synchronized
  fun setAttackModeDetached(detached: Boolean): Boolean {
    if (!prefs.armed) {
      log.logError("attackmode", "Session is not armed")
      return false
    }
    if (bleTransportActive()) {
      if (detached == bleDetached) return true
      if (detached) {
        if (!bleHid.pauseForAttackModeOff()) return false
      } else {
        if (!bleHid.resumeAdvertising()) return false
      }
      bleDetached = detached
      log.log(
        "attackmode",
        if (detached) "Bluetooth LE advertising stopped" else "Bluetooth LE advertising resumed",
      )
      refreshAndEmitStatus()
      return true
    }
    val gadgetDir = prefs.pendingGadgetDir ?: prefs.activeGadgetDir ?: run {
      log.logError("attackmode", "No TapDucky gadget is prepared")
      return false
    }
    if (!gadgetDir.matches(Regex("[A-Za-z0-9._-]+"))) return false
    val udc = prefs.sharedController ?: prefs.originalStockUdc ?: ""
    if (!detached && !udc.matches(Regex("[A-Za-z0-9._-]+"))) {
      log.logError("attackmode", "No UDC is available for rebinding")
      return false
    }
    if (detached == attackModeDetached) return true

    if (detached) releaseHeldInputBestEffort()
    val result = root.exec(
      buildAttackModeUsbScript(detached = detached, gadgetDir = gadgetDir, udcHint = udc),
      timeoutSec = 20,
    )
    val completed = result.ok || result.stdout.contains("soft_connect:") ||
      result.stdout.contains("udc_bind:") || result.stdout.contains("already_bound:")
    if (!completed) {
      log.logError(
        "attackmode",
        "Could not ${if (detached) "detach" else "rebind"} the USB gadget: ${result.stderr.trim()}",
      )
      return false
    }
    attackModeDetached = detached
    prefs.setAttackModeDetached(detached)
    val mechanism = result.stdout.trim().lineSequence().lastOrNull().orEmpty()
    log.log(
      "attackmode",
      if (detached) "USB gadget detached ($mechanism)" else "USB gadget reconnected ($mechanism)",
    )
    refreshAndEmitStatus()
    return true
  }

  fun isBleTransportActive(): Boolean = bleTransportActive()

  /**
   * ATTACKMODE inside a Bluetooth LE session: HID is already the transport,
   * OFF stops advertising and drops the host, and USB-only operands are
   * accepted but ignored with a log entry.
   */
  @Synchronized
  internal fun applyBleAttackMode(spec: AttackModeSpec): Boolean {
    if (!bleTransportActive()) return false
    if (spec.wantStorage) {
      log.log("attackmode", "STORAGE is not available over Bluetooth LE; keeping HID")
    }
    if (spec.unsupportedComposite) {
      log.log("attackmode", "Composite ATTACKMODE modes are not available over Bluetooth LE")
    }
    if (spec.vid != null || spec.pid != null || spec.vidVariable != null ||
      spec.pidVariable != null || spec.vidRandom || spec.pidRandom ||
      spec.manufacturer != null || spec.product != null || spec.serial != null ||
      spec.manufacturerRandom || spec.productRandom || spec.serialRandom
    ) {
      log.log("attackmode", "USB identity operands are ignored over Bluetooth LE")
    }
    return setAttackModeDetached(spec.wantOff)
  }

  fun restoreHostLockState() {
    val saved = savedHostLockBits ?: return
    val current = scriptLockBits(force = true) ?: return
    val changed = saved xor current
    val toggles = listOf(
      0x02 to (HidSpec.keyCodeFor("CAPSLOCK") ?: 0x39),
      0x01 to (HidSpec.keyCodeFor("NUMLOCK") ?: 0x53),
      0x04 to (HidSpec.keyCodeFor("SCROLLLOCK") ?: 0x47),
    )
    val ble = bleTransportActive()
    val path = if (ble) null else prefs.activeKeyboardDev ?: return
    for ((bit, keyCode) in toggles) {
      if (changed and bit == 0) continue
      if (ble) {
        writeKeyboardTapWithMods(0, keyCode)
      } else {
        writeKeyboardTap(path!!, mods = 0, key = keyCode)
      }
      Thread.sleep(50)
    }
  }

  private fun mediaUsage(code: String): Int? = when (code.uppercase(Locale.US)) {
    // TapDucky media aliases.
    "PLAYPAUSE", "MEDIA_PLAYPAUSE" -> 0xCD
    "STOP", "MEDIA_STOP" -> 0xB7
    "PREVIOUSSONG", "MEDIA_PREV" -> 0xB6
    "NEXTSONG", "MEDIA_NEXT" -> 0xB5
    "VOLUMEUP", "MEDIA_VOLUMEUP" -> 0xE9
    "VOLUMEDOWN", "MEDIA_VOLUMEDOWN" -> 0xEA
    "MUTE", "MEDIA_MUTE" -> 0xE2
    // DuckyScript 3.0 MEDIA names (HID consumer page).
    "POWER" -> 0x30
    "REBOOT" -> 0x31
    "SLEEP" -> 0x32
    "LOGOFF" -> 0x19C
    "EXIT" -> 0x204
    "HOME" -> 0x223
    "BACK" -> 0x224
    "FORWARD" -> 0x225
    "REFRESH" -> 0x227
    "SNAPSHOT" -> 0x65
    "PLAY" -> 0xB0
    "PAUSE" -> 0xB1
    "PLAY_PAUSE" -> 0xCD
    "NEXT_TRACK" -> 0xB5
    "PREV_TRACK" -> 0xB6
    "EJECT" -> 0xB8
    "VOLUME_UP" -> 0xE9
    "VOLUME_DOWN" -> 0xEA
    "FN" -> 0x29D
    "BRIGHT_UP" -> 0x6F
    "BRIGHT_DOWN" -> 0x70
    else -> null
  }

  private fun writeHidReport(path: String, bytes: ByteArray): Boolean {
    val hexEsc = toPrintfEsc(bytes)
    val quotedPath = shQuote(path)
    val script = "test -c $quotedPath && printf '$hexEsc' > $quotedPath"
    var attempt = 0
    while (attempt < 3) {
      val r = root.exec(script, timeoutSec = 5)
      if (r.ok) {
        return true
      }
      if (attempt < 2) {
        Thread.sleep(200L * (1L shl attempt))
        waitForActive(hidActiveGraceMs)
      }
      attempt++
    }
    return false
  }

  fun executeDuckyScript(
    script: String,
    delayMultiplier: Double = 1.0,
    executionId: String? = null,
    canShowButtonPrompt: Boolean = false,
  ) {
    val id = executionId?.takeIf { it.isNotBlank() } ?: "exec_${System.currentTimeMillis()}"
    val startedAt = android.os.SystemClock.elapsedRealtime()
    var terminalSent = false
    var reserved = false
    try {
      synchronized(executionLock) {
        check(activeExecutionId == null) { "Another script is already running" }
        val marker = File.createTempFile("keyboard-run-", ".active", context.cacheDir)
        activeKeyboardMarker = marker
        keyboardMarkerForWorker.set(marker)
        activeExecutionId = id
        cancelledExecutionId = id.takeIf { pendingCancelledExecutionId == it }
        if (cancelledExecutionId != null) pendingCancelledExecutionId = null
        reserved = true
      }
      requireReportsAllowed()
      prefs.lastExecutedScript = script
      val executor = DuckyScriptExecutor(
        manager = this,
        log = log,
        delayMultiplier = delayMultiplier,
        executionId = id,
        canShowButtonPrompt = canShowButtonPrompt,
        emitExec = { event ->
          if (event["type"] == "done" || event["type"] == "error") {
            terminalSent = true
            val elapsedMs = android.os.SystemClock.elapsedRealtime() - startedAt
            emitExec(event + ("elapsedMs" to elapsedMs))
          } else {
            emitExec(event)
          }
        },
        shouldCancel = { synchronized(executionLock) { cancelledExecutionId == id } }
      )
      executor.execute(script)
    } catch (e: Exception) {
      if (!terminalSent) {
        emitExec(mapOf(
          "type" to "error",
          "executionId" to id,
          "message" to (e.message ?: "Could not start execution"),
          "lineNumber" to (e as? DuckyExpressionSyntaxException)?.lineNumber,
          "elapsedMs" to (android.os.SystemClock.elapsedRealtime() - startedAt),
        ))
      }
      throw e
    } finally {
      setScriptJitter(null, null)
      setExfilReflectionEnabled(false)
      if (reserved) synchronized(executionLock) {
        activeKeyboardMarker?.delete()
        activeKeyboardMarker = null
        keyboardMarkerForWorker.remove()
        activeExecutionId = null
        cancelledExecutionId = null
        buttonPrompt = null
        scriptButton = null
      }
    }
  }

  fun setDialShortcutConfig(enabled: Boolean, mode: String, script: String?, name: String?) {
    val safeMode = if (mode == "payload" || mode == "last") mode else "last"
    val binding = DialShortcutBinding(
      code = "78259",
      enabled = enabled,
      mode = safeMode,
      script = script?.takeIf { it.isNotBlank() },
      name = name?.takeIf { it.isNotBlank() },
    )
    setDialShortcutBindingsTyped(listOf(binding))
  }

  fun setDialShortcutBindings(bindingsRaw: List<Map<*, *>>) {
    val out = ArrayList<DialShortcutBinding>()
    for (b in bindingsRaw) {
      val code = b["code"]?.toString()?.trim().orEmpty()
      if (code.isEmpty()) continue
      val enabled = (b["enabled"] as? Boolean) ?: false
      val modeRaw = b["mode"]?.toString()?.trim() ?: "last"
      val mode = if (modeRaw == "payload" || modeRaw == "last") modeRaw else "last"
      val script = b["script"]?.toString()?.takeIf { it.isNotBlank() }
      val name = b["name"]?.toString()?.takeIf { it.isNotBlank() }
      out.add(DialShortcutBinding(code, enabled, mode, script, name))
    }
    setDialShortcutBindingsTyped(out)
  }

  fun setDialShortcutBindingsTyped(bindings: List<DialShortcutBinding>) {
    prefs.setDialShortcutBindings(bindings)
    log.log("dial", "Dial shortcuts updated (count=${bindings.size})")
  }

  fun estimateDuckyScriptDurationMs(script: String, delayMultiplier: Double = 1.0, layoutId: Int? = null): Long {
    val mapper = layoutId?.let(::KeyboardMapper) ?: keyboardMapper
    val estimator = DuckyScriptEstimator(
      internalVariables = DuckyScriptVariables(
        ::readScriptUsbVariable,
        mapper::getStrokeForChar,
      ),
      estimateTextDuration = { text, delay -> estimateTypeStringDurationMs(text, delay, mapper) },
      estimateKeyTapDuration = ::estimateKeyTapDurationMs,
      delayMultiplier = delayMultiplier,
      onDelayClamp = { log.log("ducky", it) },
    )
    return estimator.estimate(script)
  }

  private fun emitExec(map: Map<String, Any?>) {
    main.post {
      try {
        execSinkRef.get()?.success(map)
      } catch (_: Throwable) {
      }
    }
  }

  private fun pollUdcState(): String? {
    val pendingController = prefs.sharedController.takeIf { pendingUsbRecovery }
    val knownController = pendingController ?: deferredPreparationUdc.takeIf { prefs.armed }
    val gadgetDir = prefs.pendingGadgetDir.takeIf { pendingUsbRecovery } ?: prefs.activeGadgetDir
    val script = """
      UDC_NAME=${shQuote(knownController?.takeIf { udcNameRegex.matches(it) }.orEmpty())}
      GADGET=${shQuote(gadgetDir?.takeIf { it.matches(Regex("[A-Za-z0-9._-]+")) }.orEmpty())}
      if [ -z "${'$'}UDC_NAME" ] && [ -n "${'$'}GADGET" ]; then
        for base in /config/usb_gadget /sys/kernel/config/usb_gadget; do
          UDC_NAME=${'$'}(cat "${'$'}base/${'$'}GADGET/UDC" 2>/dev/null)
          [ -z "${'$'}UDC_NAME" ] || break
        done
      fi
      if [ -n "${'$'}UDC_NAME" ]; then
        case "${'$'}UDC_NAME" in *[!A-Za-z0-9._-]*) exit 1 ;; esac
        cat "/sys/class/udc/${'$'}UDC_NAME/state" 2>/dev/null
        exit ${'$'}?
      fi
      SYS_UDC=${'$'}(getprop sys.usb.controller 2>/dev/null)
      case "${'$'}SYS_UDC" in *[!A-Za-z0-9._-]*) SYS_UDC="" ;; esac
      for candidate in "/sys/class/udc/${'$'}SYS_UDC" /sys/class/udc/*; do
        case "${'$'}{candidate##*/}" in dummy_udc*) continue ;; esac
        [ -f "${'$'}candidate/state" ] || continue
        cat "${'$'}candidate/state" 2>/dev/null
        exit ${'$'}?
      done
      exit 1
    """.trimIndent()
    val r = root.exec(script, timeoutSec = 3)
    return if (r.ok) r.stdout.trim().lowercase(Locale.US).ifEmpty { null } else null
  }

  private fun startUdcPolling() {
    if (bleSession) return
    polling = true
    scheduleUdcPoll(0)
  }

  private fun scheduleUdcPoll(delayMs: Long) {
    lifecycleExecutor.schedule({
      try {
        pollUsbSession()
      } catch (t: Throwable) {
        log.logError("udc", "Polling failed: ${t.message}")
      } finally {
        scheduleUdcPoll(if (statusRef.get().hostOsDetecting) 350L else 2000L)
      }
    }, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS)
  }

  @Synchronized
  private fun pollUsbSession() {
    // The UDC poller is started by the USB path and keeps rescheduling. A BLE
    // session owns the status snapshot; letting the poller run would replace
    // it with a USB view and could prepare a USB gadget mid-session.
    if (bleSession) return
    val current = statusRef.get()
    val next = readPhysicalStatus(current)
    if (next != current) {
      statusRef.set(next)
      emit(next)
    }
    if (next.state == "EXTERNAL") return
    if (next.supportAvailable && next.desiredArmed && !prefs.pendingSeparateGadget && !current.gadgetBound && !next.gadgetBound &&
      (!prepareAttempted || (deferredPreparationUdc != null && hostAttachedNow(next.udcState) == false))
    ) {
      prepareFromPoll()
    } else if (next.supportAvailable && !next.desiredArmed && pendingUsbRecovery &&
      (!restoreAttempted || (restoreDeferred && hostAttachedNow(next.udcState) == false))
    ) {
      restoreStockUsb()
    }
  }

  private fun parseProfile(map: Map<*, *>): Configfs.ParsedProfile {
    val id = (map["id"] ?: "").toString().ifBlank { throw IllegalArgumentException("Profile id missing") }
    val name = (map["name"] ?: "Profile").toString()
    val roleType = (map["roleType"] ?: "mouse").toString()
    val tunables = (map["tunables"] as? Map<*, *>)
    val preferredUdcRaw = (tunables?.get("preferredUdc") ?: map["preferredUdc"])?.toString()?.trim()

    fun str(key: String, fallback: String): String {
      val v = (tunables?.get(key) ?: map[key])?.toString()
      return if (v.isNullOrBlank()) fallback else v
    }

    fun intHexOrDec(key: String, fallback: Int): Int {
      val raw = (tunables?.get(key) ?: map[key])?.toString()?.trim()
      if (raw.isNullOrBlank()) return fallback
      return try {
        if (raw.startsWith("0x", ignoreCase = true)) raw.substring(2).toInt(16) else raw.toInt()
      } catch (_: Throwable) {
        fallback
      }
    }

    val manufacturer = str("manufacturer", "KaijinLab")
    val product = str("product", "GadgetFS")
    val serial = str("serialNumber", "GadgetFS:${id.take(12)}")
    val vendorId = intHexOrDec("vendorId", 0x1d6b)
    val productId = intHexOrDec(
      "productId",
      when (roleType.lowercase(Locale.US)) {
        "keyboard" -> 0x0104
        "mouse" -> 0x0104
        else -> 0x0104
      }
    )
    val maxPower = intHexOrDec("maxPowerMa", 250)
    val preferredUdc = preferredUdcRaw?.takeIf { it.isNotBlank() && udcNameRegex.matches(it) }

    return Configfs.ParsedProfile(
      id = id,
      name = name,
      roleType = roleType,
      preferredUdc = preferredUdc,
      manufacturer = manufacturer,
      product = product,
      serialNumber = serial,
      vendorId = vendorId,
      productId = productId,
      maxPowerMa = maxPower,
    )
  }

  fun writeKeyboardReport(mods: Int, keys: List<Int>) {
    requireReportsAllowed()
    if (bleTransportActive()) {
      if (!bleHid.waitForReportReady(BleHidServer.ReportKind.KEYBOARD, hidActiveGraceMs)) {
        throw bleReportUnavailable()
      }
      if (!bleHid.sendKeyboard(mods, keys)) {
        throw HidWriteException("BLE_WRITE_FAILED", "Could not send the Bluetooth LE keyboard report")
      }
      keyboardMayBeHeld = keys.isNotEmpty() || mods != 0
      return
    }
    if (!waitForActive(hidActiveGraceMs)) {
      throw HidWriteException("HID_NOT_ACTIVE", "Gadget is not active")
    }
    val path = prefs.activeKeyboardDev ?: throw IllegalStateException("Keyboard HID device not available")
    val report = keyboardReport(mods, keys)
    writeKeyboardReportsWithDelays(path, reports = listOf(report), delaysUs = emptyList())
  }

  private fun sleepCancellable(ms: Long, shouldCancel: (() -> Boolean)?): Boolean {
    if (ms <= 0) return shouldCancel?.invoke() != true
    if (shouldCancel == null) {
      Thread.sleep(ms)
      return true
    }
    val end = android.os.SystemClock.elapsedRealtime() + ms
    while (android.os.SystemClock.elapsedRealtime() < end) {
      if (shouldCancel()) return false
      val remaining = end - android.os.SystemClock.elapsedRealtime()
      Thread.sleep(min(remaining, 50L).coerceAtLeast(1L))
    }
    return !shouldCancel()
  }

  private fun waitForActive(graceMs: Long): Boolean {
    val start = System.currentTimeMillis()
    while (System.currentTimeMillis() - start < graceMs) {
      val current = statusRef.get()
      if (current.state == "ACTIVE") return true
      try {
        Thread.sleep(150)
      } catch (_: Throwable) {
      }
    }
    return statusRef.get().state == "ACTIVE"
  }

  fun isHostConnected(): Boolean {
    if (bleTransportActive()) return bleHid.isConnected()
    return statusRef.get().deviceConnected
  }

  internal fun readScriptUsbVariable(name: String): Int? {
    val status = statusRef.get()
    return when (name) {
      DuckyScriptHostOs.variable -> {
        // Read the BLE classifier live: its settle window can complete after
        // the last emitted status snapshot, and a stale snapshot would report
        // UNKNOWN to the payload. Never fall back to the USB snapshot while
        // the BLE server owns the session: that snapshot can still carry a
        // host OS inferred from an earlier USB connection.
        val bleOwnsSession = bleSession && prefs.armed
        val live = if (bleOwnsSession) bleHid.inferredHostOsName() else null
        val inferred = if (bleOwnsSession) {
          live.takeIf { bleHid.isConnected() }
        } else {
          status.inferredHostOs.takeIf { status.desiredArmed && status.deviceConnected }
        }
        Log.i(
          "TapDuckyBle",
          "Script OS read: ble=$bleOwnsSession connected=${bleHid.isConnected()} " +
            "live=$live statusOs=${status.inferredHostOs} chosen=$inferred",
        )
        DuckyScriptHostOs.encode(inferred)
      }
      "\$_CURRENT_ATTACKMODE" -> if (bleTransportActive()) {
        if (bleDetached) 0 else 1
      } else if (attackModeDetached) {
        0
      } else {
        status.scriptAttackMode
      }
      "\$_STORAGE_ACTIVE" -> if (attackModeStorage) 1 else 0
      "\$_CURRENT_VID" -> status.scriptVid
      "\$_CURRENT_PID" -> status.scriptPid
      "\$_CAPSLOCK_ON" -> if ((hostLockBits ?: 0) and 0x02 != 0) 1 else 0
      "\$_NUMLOCK_ON" -> if ((hostLockBits ?: 0) and 0x01 != 0) 1 else 0
      "\$_SCROLLLOCK_ON" -> if ((hostLockBits ?: 0) and 0x04 != 0) 1 else 0
      "\$_SAVED_CAPSLOCK_ON" -> if ((savedHostLockBits ?: 0) and 0x02 != 0) 1 else 0
      "\$_SAVED_NUMLOCK_ON" -> if ((savedHostLockBits ?: 0) and 0x01 != 0) 1 else 0
      "\$_SAVED_SCROLLLOCK_ON" -> if ((savedHostLockBits ?: 0) and 0x04 != 0) 1 else 0
      "\$_RECEIVED_HOST_LOCK_LED_REPLY" -> if (hostLockReplySeen) 1 else 0
      "\$_HOST_CONFIGURATION_REQUEST_COUNT" ->
        (scriptConfigurationRaw - scriptConfigurationBase).coerceAtLeast(0)
      else -> null
    }
  }

  /** Rebase the DuckyScript configuration-request counter at payload start. */
  fun resetScriptConfigurationCount() {
    scriptConfigurationBase = scriptConfigurationRaw
  }

  /**
   * Assignable $_HOST_CONFIGURATION_REQUEST_COUNT. Payloads (notably the
   * official OS_DETECTION extension) reset the count to zero before a probe;
   * readScriptUsbVariable keeps reporting increments from that base.
   */
  fun setScriptConfigurationCount(value: Int) {
    scriptConfigurationBase = scriptConfigurationRaw - value.coerceIn(0, 65535)
  }

  /** Install or remove the payload's jitter source for keystroke pacing. */
  internal fun setScriptJitter(active: (() -> Boolean)?, delay: ((Int) -> Int)?) {
    scriptJitterActive = active
    scriptJitterDelay = delay
  }

  private fun jitterEnabledNow(): Boolean = scriptJitterActive?.invoke() == true

  private fun jitteredDelayMs(baseMs: Int): Int {
    val base = baseMs.coerceAtLeast(0)
    if (!jitterEnabledNow()) return base
    return (scriptJitterDelay?.invoke(base) ?: base).coerceAtLeast(0)
  }

  internal fun scriptKeyStroke(character: Char): KeyStroke? = keyboardMapper.getStrokeForChar(character)

  internal fun isScriptHostOsPending(): Boolean {
    val status = statusRef.get()
    if (bleSession) {
      // Query the live classifier so DETECT_OS stops as soon as the settle
      // window completes; there is no UDC polling loop to refresh status.
      // Use the in-memory session flags, not the status snapshot: the latter
      // can briefly describe the previous USB session right after arming.
      return prefs.armed && (!bleHid.isConnected() || bleHid.isHostOsDetecting())
    }
    return status.desiredArmed && status.hostOsDetectionAvailable &&
      (!status.deviceConnected || status.hostOsDetecting)
  }

  /**
   * Authoritative precondition for changing the USB configuration. Unknown
   * state is reported as attached so callers never touch the UDC blindly.
   */
  fun isHostAttached(): Boolean = hostAttachedNow() != false

  fun isUdcConfigured(): Boolean {
    if (bleTransportActive()) return false
    return statusRef.get().deviceConnected
  }

  fun isKeyboardWriterReady(): Boolean =
    if (bleTransportActive()) bleHid.isKeyboardReady() else statusRef.get().keyboardWriterReady

  fun isMouseWriterReady(): Boolean =
    if (bleTransportActive()) {
      bleHid.isReportReady(BleHidServer.ReportKind.MOUSE)
    } else {
      statusRef.get().mouseWriterReady
    }

  fun isActive(): Boolean =
    if (bleTransportActive()) true else statusRef.get().gadgetBound

  private fun requireReportsAllowed() {
    if (!prefs.armed) {
      throw HidWriteException("SESSION_DISARMED", "Session is not armed")
    }
    if (bleTransportActive()) return
    val status = statusRef.get()
    if (!status.gadgetBound) {
      throw HidWriteException("HID_NOT_READY", status.message ?: "USB HID is still being prepared")
    }
  }

  fun waitForHostConnected(timeoutMs: Long): Boolean {
    val start = System.currentTimeMillis()
    while (System.currentTimeMillis() - start < timeoutMs) {
      if (isHostConnected()) return true
      try {
        Thread.sleep(200)
      } catch (_: Throwable) {
      }
    }
    return isHostConnected()
  }

  fun waitForCondition(timeoutMs: Long, predicate: () -> Boolean): Boolean {
    val start = System.currentTimeMillis()
    while (System.currentTimeMillis() - start < timeoutMs) {
      if (predicate()) return true
      try {
        Thread.sleep(200)
      } catch (_: Throwable) {
      }
    }
    return predicate()
  }

  @Synchronized
  internal fun releaseHeldInputBestEffort(): Boolean {
    if (!keyboardMayBeHeld && !mouseButtonsMayBeHeld) return true
    // Use the server flag rather than bleTransportActive(): disarm clears
    // prefs.armed before the release runs, and going through the USB branch
    // would leave a BLE host holding the key or mouse button.
    if (bleSession) {
      try {
        if (keyboardMayBeHeld) {
          keyboardMayBeHeld = !bleHid.sendKeyboard(0, emptyList())
        }
        if (mouseButtonsMayBeHeld) {
          mouseButtonsMayBeHeld = !bleHid.sendMouse(0, 0, 0, 0)
        }
        if (keyboardMayBeHeld || mouseButtonsMayBeHeld) {
          log.logError("hid", "Could not send all Bluetooth LE release reports")
        }
        return !keyboardMayBeHeld && !mouseButtonsMayBeHeld
      } catch (t: Exception) {
        log.logError("hid", "Could not release held Bluetooth LE input: ${t.message}")
        return false
      }
    }
    try {
      val dir = prefs.activeGadgetDir ?: return false
      val probe = probeSavedSession(dir) as? SessionProbe.Bound ?: return false
      if (probe.udcState != "configured" || !probe.devicesReady) return false
      val udc = readActiveUdcName() ?: return false
      if (keyboardMayBeHeld) {
        keyboardMayBeHeld = !sendReleaseReport(udc, probe.keyboard, keyboardReport(0, emptyList()))
      }
      if (mouseButtonsMayBeHeld) {
        mouseButtonsMayBeHeld = !sendReleaseReport(udc, probe.mouse, byteArrayOf(1, 0, 0, 0, 0))
      }
      if (keyboardMayBeHeld || mouseButtonsMayBeHeld) {
        log.logError("hid", "Could not send all release reports")
      }
      return !keyboardMayBeHeld && !mouseButtonsMayBeHeld
    } catch (t: Exception) {
      log.logError("hid", "Could not release held input: ${t.message}")
      return false
    }
  }

  private fun sendReleaseReport(udc: String, path: String?, bytes: ByteArray): Boolean {
    if (path == null) return false
    val quotedPath = shQuote(path)
    return root.exec(
      "[ \"\$(cat /sys/class/udc/$udc/state)\" = configured ] && [ -c $quotedPath ] && " +
        "printf '${toPrintfEsc(bytes)}' | dd of=$quotedPath conv=nocreat,notrunc status=none",
      timeoutSec = 2,
    ).ok
  }

  private fun writeKeyboardTap(
    path: String,
    mods: Int,
    key: Int,
    requestedHoldUs: Int = DEFAULT_KEY_HOLD_US,
    heldModifiers: Int = 0,
    extraKeys: List<Int> = emptyList(),
  ) {
    val baseline = keyboardReport(heldModifiers, extraKeys)
    val down = keyboardPressReport(mods, key, extraKeys)
    writeKeyboardReportsWithDelays(
      path,
      reports = listOf(baseline, down, baseline),
      delaysUs = keyboardTiming.delaysFor(3, requestedHoldUs)
    )
    val waitMs = jitteredDelayMs(0)
    if (waitMs > 0) sleepCancellable(waitMs.toLong(), null)
  }

  private fun typeText(
    path: String,
    text: String,
    extraModifiers: Int = 0,
    extraKeys: List<Int> = emptyList(),
    shouldCancel: (() -> Boolean)? = null,
  ) {
    var idx = 0
    var charsSinceFlush = 0
    while (idx < text.length) {
      if (shouldCancel?.invoke() == true) return
      val end = min(text.length, idx + maxTypedCharsPerBatch)
      val chunk = text.substring(idx, end)
      typeTextChunk(path, chunk, extraModifiers, extraKeys)
      charsSinceFlush += chunk.length
      if (charsSinceFlush >= flushEveryChars) {
        if (!sleepCancellable(flushDelayMs.toLong(), shouldCancel)) return
        charsSinceFlush = 0
      }
      idx = end
    }
  }

  private fun typeTextChunk(
    path: String,
    chunk: String,
    extraModifiers: Int,
    extraKeys: List<Int>,
  ) {
    val strokes = ArrayList<KeyStroke>(chunk.length)
    for (ch in chunk) {
      val s = keyboardMapper.getStrokeForChar(ch)
      if (s != null) {
        strokes.add(s)
      } else if (addComposedUnicodeStrokes(ch, strokes)) {
        // Handled as a layout-specific dead-key accent followed by the base character.
      } else {
        addFallbackStrokes(ch, strokes)
      }
    }
    if (strokes.isEmpty()) return

    val timing = keyboardTiming

    val reports = ArrayList<ByteArray>(1 + strokes.size * 4)
    reports.add(keyboardReport(extraModifiers, extraKeys))
    for (stroke in strokes) {
      addStrokeReports(reports, stroke, extraModifiers, extraKeys)
    }
    writeKeyboardReportsWithDelays(path, reports, timing.delaysFor(reports.size))
  }

  private fun addStrokeReports(
    reports: MutableList<ByteArray>,
    stroke: KeyStroke,
    extraModifiers: Int = 0,
    extraKeys: List<Int> = emptyList(),
  ) {
    val mods = stroke.modifiers or extraModifiers
    val baseline = keyboardReport(extraModifiers, extraKeys)
    reports.add(keyboardPressReport(mods, stroke.keyCode, extraKeys))
    reports.add(baseline)
    stroke.terminatorKeyCode?.let { key ->
      reports.add(keyboardPressReport(extraModifiers, key, extraKeys))
      reports.add(baseline)
    }
  }

  private fun addFallbackStrokes(ch: Char, strokes: MutableList<KeyStroke>) {
    when (unicodeFallbackMode) {
      "skip" -> return
      "warn" -> {
        val c = if (ch.code in 32..126) ch.toString() else "U+${ch.code.toString(16)}"
        log.log("kbd", "Skipping unsupported char: $c")
        return
      }
      "ascii" -> {
        val ascii = transliterateToAscii(ch)
        if (ascii.isEmpty()) {
          val fallback = '?'
          keyboardMapper.getStrokeForChar(fallback)?.let { strokes.add(it) }
          log.log("kbd", "Transliterate failed; using '?' for U+${ch.code.toString(16)}")
          return
        }
        for (c in ascii) {
          val s = keyboardMapper.getStrokeForChar(c)
          if (s != null) strokes.add(s)
        }
      }
    }
  }

  private fun addComposedUnicodeStrokes(
    ch: Char,
    strokes: MutableList<KeyStroke>,
    mapper: KeyboardMapper = keyboardMapper,
  ): Boolean {
    val normalized = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
    if (normalized.length < 2) return false

    val base = normalized[0]
    val accent = combiningAccentToDeadKey(normalized.substring(1)) ?: return false
    val accentStroke = mapper.getStrokeForChar(accent) ?: return false
    val baseStroke = mapper.getStrokeForChar(base) ?: return false

    strokes.add(KeyStroke(accentStroke.modifiers, accentStroke.keyCode))
    strokes.add(baseStroke)
    return true
  }

  private fun combiningAccentToDeadKey(combiningMarks: String): Char? {
    if (combiningMarks.length != 1) return null
    return when (combiningMarks[0]) {
      '\u0300' -> '`'
      '\u0301' -> '´'
      '\u0302' -> '^'
      '\u0303' -> '~'
      '\u0306' -> '˘'
      '\u0307' -> '˙'
      '\u0308' -> '¨'
      '\u030A' -> '°'
      '\u030B' -> '˝'
      '\u030C' -> 'ˇ'
      '\u0327' -> '¸'
      '\u0328' -> '˛'
      else -> null
    }
  }

  private fun countFallbackChars(ch: Char, mapper: KeyboardMapper): Int {
    return when (unicodeFallbackMode) {
      "skip", "warn" -> 0
      "ascii" -> {
        val ascii = transliterateToAscii(ch)
        val out = if (ascii.isEmpty()) "?" else ascii
        var count = 0
        for (c in out) {
          if (mapper.getStrokeForChar(c) != null) {
            count++
          }
        }
        count
      }
      else -> 0
    }
  }

  private fun handleUnsupportedChar(
    path: String,
    ch: Char,
    delayMs: Int,
    withPerCharDelay: Boolean,
    extraModifiers: Int = 0,
    extraKeys: List<Int> = emptyList(),
    shouldCancel: (() -> Boolean)? = null,
  ) {
    if (shouldCancel?.invoke() == true) return
    val composedStrokes = ArrayList<KeyStroke>(2)
    if (addComposedUnicodeStrokes(ch, composedStrokes)) {
      val reports = ArrayList<ByteArray>(1 + composedStrokes.size * 4)
      reports.add(keyboardReport(extraModifiers, extraKeys))
      for (stroke in composedStrokes) {
        addStrokeReports(reports, stroke, extraModifiers, extraKeys)
      }
      writeKeyboardReportsWithDelays(
        path,
        reports = reports,
        delaysUs = keyboardTiming.delaysFor(reports.size)
      )
      if (withPerCharDelay && delayMs > 0 &&
        !sleepCancellable(delayMs.toLong(), shouldCancel)) return
      return
    }

    when (unicodeFallbackMode) {
      "skip" -> return
      "warn" -> {
        val c = if (ch.code in 32..126) ch.toString() else "U+${ch.code.toString(16)}"
        log.log("kbd", "Skipping unsupported char: $c")
      }
      "ascii" -> {
        val ascii = transliterateToAscii(ch)
        val out = if (ascii.isEmpty()) "?" else ascii
        for (c in out) {
          if (shouldCancel?.invoke() == true) return
          val stroke = keyboardMapper.getStrokeForChar(c)
          if (stroke != null) {
            val reports = ArrayList<ByteArray>(5)
            reports.add(keyboardReport(extraModifiers, extraKeys))
            addStrokeReports(reports, stroke, extraModifiers, extraKeys)
            writeKeyboardReportsWithDelays(
              path,
              reports = reports,
              delaysUs = keyboardTiming.delaysFor(reports.size)
            )
            if (withPerCharDelay && delayMs > 0 &&
              !sleepCancellable(delayMs.toLong(), shouldCancel)) return
          }
        }
      }
    }
  }

  private fun transliterateToAscii(ch: Char): String {
    val normalized = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
    val sb = StringBuilder()
    for (c in normalized) {
      if (c.code <= 0x7E && c.code >= 0x20) {
        sb.append(c)
      }
    }
    return sb.toString()
  }

  @Synchronized
  private fun writeKeyboardReportsWithDelays(
    path: String,
    reports: List<ByteArray>,
    delaysUs: List<Int>
  ) {
    if (reports.isEmpty()) return
    requireReportsAllowed()
    if (reports.any { report -> report.any { it != 0.toByte() } }) keyboardMayBeHeld = true
    val usleepSnippet = """
      USLP=""
      if command -v toybox >/dev/null 2>&1 && toybox usleep 1 >/dev/null 2>&1; then
        USLP="toybox usleep"
      elif command -v usleep >/dev/null 2>&1; then
        USLP="usleep"
      elif command -v busybox >/dev/null 2>&1 && busybox usleep 1 >/dev/null 2>&1; then
        USLP="busybox usleep"
      fi
    """.trimIndent()

    val marker = keyboardMarkerForWorker.get()
    val writes = buildKeyboardBatchWrites(reports, delaysUs, marker)
    val watchdog = marker?.let(::keyboardBatchWatchdog).orEmpty()

    val script = """
      set -e
      P=${shQuote(path)}
      [ -c "${'$'}P" ]
      $usleepSnippet
      exec 3> "${'$'}P"
      $watchdog
      $writes

    """.trimIndent()

    // A failed batch can already have sent a prefix of its reports to the host.
    val result = root.exec(script, timeoutSec = 8)
    if (result.ok) {
      keyboardMayBeHeld = reports.last().any { it != 0.toByte() }
      return
    }
    if (marker != null && (result.exitCode == KEYBOARD_BATCH_CANCELLED || result.exitCode == KEYBOARD_BATCH_KILLED)) {
      val stopRequested = synchronized(executionLock) { cancelledExecutionId == activeExecutionId }
      if (stopRequested) return
    }
    val detail = result.stderr.trim().ifEmpty { result.stdout.trim() }
    throw HidWriteException(
      "HID_WRITE_FAILED",
      "Failed to write keyboard reports to $path. $detail"
    )
  }

  @Synchronized
  private fun writeMouseReport(path: String, bytes: ByteArray) {
    requireReportsAllowed()
    val buttonsHeld = bytes[1] != 0.toByte()
    if (buttonsHeld) mouseButtonsMayBeHeld = true
    val hexEsc = toPrintfEsc(bytes)
    val quotedPath = shQuote(path)
    val script = "test -c $quotedPath && printf '$hexEsc' > $quotedPath"
    // Replaying a relative movement or scroll report would apply it twice.
    val result = root.exec(script, timeoutSec = 5)
    if (result.ok) {
      mouseButtonsMayBeHeld = buttonsHeld
      return
    }
    val detail = result.stderr.trim().ifEmpty { result.stdout.trim() }
    throw HidWriteException(
      "HID_MOUSE_WRITE_FAILED",
      "Failed to write HID report to $path. $detail"
    )
  }


  private fun ensureConfigfsAvailable(): Boolean {
    val fast = root.exec("test -d /config/usb_gadget || test -d /sys/kernel/config/usb_gadget")
    if (fast.ok) return true
    val script = """
      if [ -d /config ] && [ ! -d /config/usb_gadget ]; then
        mount | grep -q " /config " || mount -t configfs none /config 2>/dev/null
      fi
      if [ -d /sys/kernel ] && [ ! -d /sys/kernel/config/usb_gadget ]; then
        mkdir -p /sys/kernel/config 2>/dev/null
        mount | grep -q " /sys/kernel/config " || mount -t configfs none /sys/kernel/config 2>/dev/null
      fi
      test -d /config/usb_gadget || test -d /sys/kernel/config/usb_gadget
    """.trimIndent()
    val mounted = root.exec(script, timeoutSec = 10)
    return mounted.ok
  }

  internal sealed interface SessionProbe {
    val scriptAttackMode: Int?
      get() = when (this) {
        is Bound -> storage?.let { if (it) 3 else 1 }
        is StorageOnly -> 2
        Unbound -> 0
        Unknown -> null
      }
    val vid: Int? get() = null
    val pid: Int? get() = null

    data class Bound(
      val role: String,
      val keyboard: String?,
      val mouse: String?,
      val media: String?,
      val udcState: String?,
      val devicesReady: Boolean,
      override val vid: Int? = null,
      override val pid: Int? = null,
      val storage: Boolean? = null,
    ) : SessionProbe
    data class StorageOnly(override val vid: Int?, override val pid: Int?) : SessionProbe
    data object Unbound : SessionProbe
    data object Unknown : SessionProbe
  }

  private fun probeSavedSession(gadgetDir: String): SessionProbe {
    val shared = prefs.pendingSharedGadget && gadgetDir == prefs.pendingGadgetDir
    if (!gadgetDir.matches(Regex("[A-Za-z0-9._-]+")) ||
      (!shared && !gadgetDir.startsWith("gadgetfs_"))) return SessionProbe.Unknown
    val r = root.exec(Configfs.buildProbeSessionScript(gadgetDir, shared), timeoutSec = 5)
    if (!r.ok) return SessionProbe.Unknown
    val lines = r.stdout.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    if (lines == listOf("unbound")) return SessionProbe.Unbound
    if (lines.firstOrNull() != "bound") return SessionProbe.Unknown
    val udcState = lines.getOrNull(1)?.takeIf { it.startsWith("state=") }
      ?.substringAfter('=')?.trim()?.lowercase(Locale.US)?.ifEmpty { null }
    val prefix = if (shared) "hid.tapducky" else "hid.usb"
    val functions = lines.drop(2).associate { line -> line.substringBefore('=') to line.substringAfter('=') }
    val vid = hak5UsbId(functions["vid"])
    val pid = hak5UsbId(functions["pid"])
    val attackMode = functions["attack_mode"]
    val devicesReady = functions["devices_ready"] == "1"
    val first = functions["${prefix}0"]
      ?: return if (attackMode == "2") SessionProbe.StorageOnly(vid, pid) else SessionProbe.Unknown
    val second = functions["${prefix}1"]
    val firstDev = hidDevicePath(first.substringAfter(':')) ?: return SessionProbe.Unknown
    val secondDev = hidDevicePath(second?.substringAfter(':'))
    val thirdDev = hidDevicePath(functions["${prefix}2"]?.substringAfter(':'))
    val binding = when (first.substringBefore(':')) {
      "1" -> if (second == null) {
        SessionProbe.Bound("keyboard", firstDev, null, null, udcState, devicesReady)
      } else {
        if (secondDev == null) return SessionProbe.Unknown
        val media = thirdDev ?: secondDev.takeIf { second.substringBefore(':') == "0" }
        SessionProbe.Bound("composite", firstDev, secondDev, media, udcState, devicesReady)
      }
      "0", "2" -> SessionProbe.Bound("mouse", null, firstDev, firstDev, udcState, devicesReady)
      else -> return SessionProbe.Unknown
    }
    val expectedRole = prefs.activeRoleType.takeIf { prefs.activeGadgetDir == gadgetDir }
      ?: prefs.desiredRole.takeIf { shared }
    return if (expectedRole == null || binding.role == expectedRole.lowercase(Locale.US)) {
      binding.copy(
        vid = vid,
        pid = pid,
        storage = when (attackMode) {
          "1" -> false
          "3" -> true
          else -> null
        },
      )
    } else SessionProbe.Unknown
  }

  private fun startForeground(title: String) {
    val intent = Intent(context, GadgetForegroundService::class.java).apply {
      putExtra(GadgetForegroundService.EXTRA_TITLE, title)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      ContextCompat.startForegroundService(context, intent)
    } else {
      context.startService(intent)
    }
  }

  private fun stopForeground() {
    try {
      context.stopService(Intent(context, GadgetForegroundService::class.java))
    } catch (_: Throwable) {
    }
  }

  private fun setState(state: String, activeProfileId: String?, message: String?) {
    val current = statusRef.get()
    val next = current.copy(
      state = state,
      activeProfileId = activeProfileId,
      activeRoleType = current.activeRoleType ?: prefs.activeRoleType,
      message = message,
      hostConfigurationRequestCount = hostConfigurationRequestCount,
      desiredArmed = prefs.armed,
      gadgetBound = current.gadgetBound,
      prepared = current.prepared,
    )
    statusRef.set(next)
    emit(next)
  }

  private fun setError(message: String) {
    if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
      Log.d("TapDuckyUsb", message.take(512))
    }
    val current = statusRef.get().withoutScriptUsbInfo()
    val next = current.copy(
      state = "ERROR",
      message = message,
      hostConfigurationRequestCount = hostConfigurationRequestCount,
      desiredArmed = prefs.armed,
      gadgetBound = current.gadgetBound,
      prepared = current.prepared,
    )
    statusRef.set(next)
    emit(next)
    log.logError("gadget", message)
  }

  private fun kernelVersionBase(unameR: String): String {
    val trimmed = unameR.trim()
    if (trimmed.isEmpty()) return "Unknown"
    val first = trimmed.split(Regex("[\\s\\-\\+]")).firstOrNull()?.trim()
    return first?.takeIf { it.isNotEmpty() } ?: trimmed
  }

  private fun readKernelUnameR(): String? {
    val r = root.exec("uname -r 2>/dev/null || true", timeoutSec = 5)
    val v = r.stdout.lineSequence().firstOrNull()?.trim()?.trim('\r')
    return v?.takeIf { it.isNotBlank() }
  }

  private fun readKernelConfigConfigfsLines(): String? {
    val script = """
      if [ -r /proc/config.gz ]; then
        ( toybox gzip -dc /proc/config.gz 2>/dev/null \
          || toybox gunzip -c /proc/config.gz 2>/dev/null \
          || gunzip -c /proc/config.gz 2>/dev/null \
          || busybox zcat /proc/config.gz 2>/dev/null \
          || zcat /proc/config.gz 2>/dev/null ) \
        | grep -i configfs \
        | sed 's/^# //; s/ is not set/=NOT_SET/' || true
        exit 0
      fi

      CFG="/boot/config-`uname -r 2>/dev/null`"
      if [ -r "${'$'}CFG" ]; then
        cat "${'$'}CFG" 2>/dev/null \
        | grep -i configfs \
        | sed 's/^# //; s/ is not set/=NOT_SET/' || true
        exit 0
      fi

      echo "__NO_KERNEL_CONFIG__"
    """.trimIndent()
    val r = root.exec(script, timeoutSec = 15)
    val out = r.stdout.trim()
    if (out.isEmpty()) return null
    if (out.contains("__NO_KERNEL_CONFIG__")) return null
    return out
  }

  private fun readKernelConfigFlags(keys: List<String>): Map<String, String> {
    val uniqueKeys = LinkedHashSet(keys)
    val out = LinkedHashMap<String, String>()
    for (k in uniqueKeys) out[k] = "Unknown"
    val raw = readKernelConfigConfigfsLines() ?: return out
    val parsed = HashMap<String, String>(512)
    for (line in raw.lineSequence()) {
      val l = line.trim()
      if (l.isEmpty()) continue
      val idx = l.indexOf('=')
      if (idx <= 0) continue
      val name = l.substring(0, idx).trim()
      val value = l.substring(idx + 1).trim()
      if (name.startsWith("CONFIG_")) parsed[name] = value
    }
    for (k in uniqueKeys) {
      val v = parsed[k] ?: continue
      out[k] = when (v.lowercase(Locale.US)) {
        "y" -> "Yes"
        "m" -> "Module"
        "not_set" -> "Not set"
        "n" -> "No"
        else -> v
      }
    }
    return out
  }

  private fun collectKernelConfigInfo(): Map<String, Any?> {
    val keys = listOf(
      "CONFIG_CONFIGFS_FS",
      "CONFIG_IIO_CONFIGFS",
      "CONFIG_PCI_ENDPOINT_CONFIGFS",
      "CONFIG_USB_CONFIGFS",
      "CONFIG_USB_CONFIGFS_ACM",
      "CONFIG_USB_CONFIGFS_ECM",
      "CONFIG_USB_CONFIGFS_ECM_SUBSET",
      "CONFIG_USB_CONFIGFS_EEM",
      "CONFIG_USB_CONFIGFS_F_ACC",
      "CONFIG_USB_CONFIGFS_F_AUDIO_SRC",
      "CONFIG_USB_CONFIGFS_F_CCID",
      "CONFIG_USB_CONFIGFS_F_CDEV",
      "CONFIG_USB_CONFIGFS_F_DIAG",
      "CONFIG_USB_CONFIGFS_F_EMS",
      "CONFIG_USB_CONFIGFS_F_FS",
      "CONFIG_USB_CONFIGFS_F_GSI",
      "CONFIG_USB_CONFIGFS_F_HID",
      "CONFIG_USB_CONFIGFS_F_LB_SS",
      "CONFIG_USB_CONFIGFS_F_MIDI",
      "CONFIG_USB_CONFIGFS_F_PRINTER",
      "CONFIG_USB_CONFIGFS_F_QDSS",
      "CONFIG_USB_CONFIGFS_F_UAC1",
      "CONFIG_USB_CONFIGFS_F_UAC1_LEGACY",
      "CONFIG_USB_CONFIGFS_F_UAC2",
      "CONFIG_USB_CONFIGFS_F_UVC",
      "CONFIG_USB_CONFIGFS_MASS_STORAGE",
      "CONFIG_USB_CONFIGFS_NCM",
      "CONFIG_USB_CONFIGFS_OBEX",
      "CONFIG_USB_CONFIGFS_RNDIS",
      "CONFIG_USB_CONFIGFS_SERIAL",
      "CONFIG_USB_CONFIGFS_UEVENT",
    )
    val unameR = readKernelUnameR()
    val kver = if (!unameR.isNullOrBlank()) kernelVersionBase(unameR) else "Unknown"
    val flags = if (checkRoot()) readKernelConfigFlags(keys) else keys.associateWith { "Unknown" }
    val out = LinkedHashMap<String, Any?>()
    out["KERNEL_VERSION"] = kver
    for ((k, v) in flags) out[k] = v
    return out
  }

  private fun collectActiveHidReportDiagnostics(): Map<String, Any?> {
    return collectHidReportDiagnostics(prefs.activeGadgetDir)
  }

  private fun collectHidReportDiagnostics(gadgetDirRaw: String?): Map<String, Any?> {
    val gadgetDir = gadgetDirRaw?.replace("\"", "")?.replace("'", "") ?: return mapOf("status" to "no_active_gadget")
    val quotedGadgetDir = shQuote(gadgetDir)
    val shared = prefs.pendingSharedGadget && gadgetDir == prefs.pendingGadgetDir
    val script = buildHidReportDiagnosticsScript(quotedGadgetDir, shared)
    val r = root.exec(script, timeoutSec = 4)
    if (!r.ok) {
      return mapOf(
        "status" to "collect_failed",
        "exitCode" to r.exitCode,
        "stderr" to r.stderr.trim(),
      )
    }

    val result = LinkedHashMap<String, Any?>()
    for (raw in r.stdout.lineSequence()) {
      val line = raw.trim()
      if (line.isEmpty()) continue
      if (line == "status=no_gadget_dir") {
        result["status"] = "no_gadget_dir"
        continue
      }
      if (line.startsWith("status=")) {
        result["status"] = line.substringAfter("status=")
        continue
      }
      val parts = line.split("|")
      if (parts.size != 3) continue
      val fn = parts[0]
      result["$fn.len"] = parts[1].removePrefix("LEN=")
      result["$fn.headHex"] = parts[2].removePrefix("HEAD=")
    }
    if (result.isEmpty()) result["status"] = "missing_report_desc"
    else if (!result.containsKey("status")) result["status"] = "ok"
    return result
  }

  private fun buildHidReportDiagnosticsScript(quotedGadgetDir: String, shared: Boolean): String {
    return """
      GADGET_DIR=$quotedGadgetDir
      FOUND=0
      for CFGBASE in /config/usb_gadget /sys/kernel/config/usb_gadget; do
        G="${'$'}CFGBASE/${'$'}GADGET_DIR"
        if [ ! -d "${'$'}G" ]; then
          continue
        fi
        FOUND=1
        for FN in hid.usb0 hid.usb1 hid.usb2; do
          INSTANCE="${'$'}FN"
          if [ "$shared" = "true" ]; then
            INSTANCE="hid.tapducky${'$'}{FN#hid.usb}"
          fi
          RD="${'$'}G/functions/${'$'}INSTANCE/report_desc"
          [ -f "${'$'}RD" ] || continue
          LEN=0
          HEX=
          if command -v xxd >/dev/null 2>&1; then
            HEX=$(xxd -p "${'$'}RD" 2>/dev/null | tr -cd '0-9a-fA-F' | tr 'A-F' 'a-f')
          elif command -v od >/dev/null 2>&1; then
            HEX=$(od -An -v -tx1 "${'$'}RD" 2>/dev/null | tr -cd '0-9a-fA-F' | tr 'A-F' 'a-f')
          fi
          LEN=$(( ${'$'}{#HEX} / 2 ))
          echo "${'$'}CFGBASE:${'$'}FN|LEN=${'$'}LEN|HEAD=${'$'}HEX"
        done
      done
      if [ "${'$'}FOUND" = "0" ]; then
        echo "status=no_gadget_dir"
      fi
    """.trimIndent()
  }

  private fun expectedHidDescriptorLengths(roleType: String): Map<String, Int> {
    return when (roleType.lowercase(Locale.US)) {
      "mouse" -> mapOf("hid.usb0" to HidSpec.AUX_REPORT_DESC.size)
      "keyboard" -> mapOf("hid.usb0" to HidSpec.KEYBOARD_REPORT_DESC.size)
      else -> mapOf(
        "hid.usb0" to HidSpec.KEYBOARD_REPORT_DESC.size,
        "hid.usb1" to HidSpec.AUX_REPORT_DESC.size,
      )
    }
  }

  private fun expectedHidDescriptorHex(roleType: String): Map<String, String> {
    return when (roleType.lowercase(Locale.US)) {
      "mouse" -> mapOf("hid.usb0" to bytesToHex(HidSpec.AUX_REPORT_DESC))
      "keyboard" -> mapOf("hid.usb0" to bytesToHex(HidSpec.KEYBOARD_REPORT_DESC))
      else -> mapOf(
        "hid.usb0" to bytesToHex(HidSpec.KEYBOARD_REPORT_DESC),
        "hid.usb1" to bytesToHex(HidSpec.AUX_REPORT_DESC),
      )
    }
  }

  private fun parseDescriptorLengthFromDiagnostics(diag: Map<String, Any?>, functionName: String): Int? {
    val key = diag.keys.firstOrNull { it.endsWith("$functionName.len") } ?: return null
    return diag[key]?.toString()?.trim()?.toIntOrNull()
  }

  private fun parseDescriptorHeadFromDiagnostics(diag: Map<String, Any?>, functionName: String): String? {
    val key = diag.keys.firstOrNull { it.endsWith("$functionName.headHex") } ?: return null
    return diag[key]?.toString()?.trim()?.lowercase(Locale.US)
  }

  private fun bytesToHex(bytes: ByteArray): String {
    val sb = StringBuilder(bytes.size * 2)
    for (b in bytes) {
      sb.append(String.format(java.util.Locale.US, "%02x", b.toInt() and 0xFF))
    }
    return sb.toString()
  }

  private fun validateActiveHidReportDescriptors(profile: Configfs.ParsedProfile, gadgetDir: String): String? {
    val expected = expectedHidDescriptorLengths(profile.roleType)
    val expectedHex = expectedHidDescriptorHex(profile.roleType)
    val diag = collectHidReportDiagnostics(gadgetDir)
    val status = diag["status"]?.toString()
    if (status == "collect_failed") {
      return "Could not collect HID report descriptor metadata from gadget"
    }
    if (status == "no_active_gadget" || status == "no_gadget_dir") {
      return "No active HID gadget directory found while validating descriptors"
    }

    val errors = ArrayList<String>()
    for ((fn, expectedLen) in expected) {
      val actual = parseDescriptorLengthFromDiagnostics(diag, fn)
      if (actual == null) {
        errors.add("$fn: descriptor missing")
      } else if (actual != expectedLen) {
        errors.add("$fn: len=$actual expected=$expectedLen")
      } else {
        val expectedHexValue = expectedHex[fn]
        val actualHead = parseDescriptorHeadFromDiagnostics(diag, fn)
        if (expectedHexValue != null) {
          if (actualHead.isNullOrEmpty()) {
            errors.add("$fn: descriptor readback unavailable")
          } else if (actualHead != expectedHexValue) {
            val actualPrefix = actualHead.take(expectedHexValue.length)
            errors.add("$fn: descriptor mismatch; first bytes $actualPrefix expected $expectedHexValue")
          }
        }
      }
    }
    return if (errors.isEmpty()) null else errors.joinToString("; ")
  }

  fun getDiagnostics(): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    out["timestampMs"] = System.currentTimeMillis()
    out["status"] = getStatusSnapshot().toMap()
    try {
      out["kernelConfig"] = collectKernelConfigInfo()
    } catch (t: Throwable) {
      out["kernelConfigError"] = t.toString()
    }
    try {
      val raw = readKernelConfigConfigfsLines()
      out["kernelConfigRawFirstLines"] = raw?.lineSequence()?.take(60)?.toList() ?: emptyList<String>()
    } catch (t: Throwable) {
      out["kernelConfigRawError"] = t.toString()
    }
    try {
      out["rootId"] = root.exec("id").stdout.trim()
    } catch (t: Throwable) {
      out["rootIdError"] = t.toString()
    }
    try {
      out["sysUsbController"] = root.exec("getprop sys.usb.controller").stdout.trim()
    } catch (t: Throwable) {
      out["sysUsbControllerError"] = t.toString()
    }
    try {
      out["udcList"] = listUdcs()
    } catch (t: Throwable) {
      out["udcListError"] = t.toString()
    }
    try {
      out["activeHidReportDescriptor"] = collectActiveHidReportDiagnostics()
    } catch (t: Throwable) {
      out["activeHidReportDescriptorError"] = t.toString()
    }
    try {
      val bases = listOf("/config/usb_gadget", "/sys/kernel/config/usb_gadget")
      val existing = ArrayList<String>()
      for (b in bases) {
        val ec = root.exec("test -d $b").exitCode
        if (ec == 0) existing.add(b)
      }
      out["configfsBases"] = existing
      out["configfsMount"] = root.exec("mount | grep -i configfs || true").stdout.trim()
    } catch (t: Throwable) {
      out["configfsError"] = t.toString()
    }
    try {
      out["paths"] = mapOf(
        "config" to root.exec("ls -ld /config 2>/dev/null || echo MISSING").stdout.trim(),
        "sysKernelConfig" to root.exec("ls -ld /sys/kernel/config 2>/dev/null || echo MISSING").stdout.trim(),
        "sysClassUdc" to root.exec("ls -ld /sys/class/udc 2>/dev/null || echo MISSING").stdout.trim(),
      )
    } catch (t: Throwable) {
      out["pathsError"] = t.toString()
    }
    try {
      val gadgets = ArrayList<String>()
      val basesForList = listOf("/config/usb_gadget", "/sys/kernel/config/usb_gadget")
      for (b in basesForList) {
        val list = root.exec("ls -1 $b 2>/dev/null || true").stdout
          .split("\n")
          .map { it.trim() }
          .filter { it.isNotEmpty() }
        for (g in list) {
          gadgets.add("$b/$g")
        }
      }
      out["existingGadgetsInConfig"] = gadgets
    } catch (t: Throwable) {
      out["existingGadgetsError"] = t.toString()
    }
    try {
      val current = statusRef.get()
      out["currentUdcState"] = current.udcState ?: "not_polling"
      out["deviceConnected"] = current.deviceConnected
    } catch (t: Throwable) {
      out["udcStateError"] = t.toString()
    }
    return out
  }

  private fun emit(status: Status) {
    val map = status.toMap()
    main.post {
      try {
        sinkRef.get()?.success(map)
      } catch (_: Throwable) {
      }
    }
  }

  private fun effectiveDelayUsForEstimate(us: Int): Int {
    val floorUs = calibratedDelayFloorUs ?: run {
      val v = calibrateDelayFloorUs()
      calibratedDelayFloorUs = v
      v
    }
    return maxOf(us, floorUs)
  }

  private fun supportsUsleep(): Boolean {
    val cached = cachedUsleepSupport
    if (cached != null) return cached
    val script = """
      if command -v toybox >/dev/null 2>&1 && toybox usleep 1 >/dev/null 2>&1; then
        exit 0
      fi
      if command -v usleep >/dev/null 2>&1; then
        exit 0
      fi
      if command -v busybox >/dev/null 2>&1 && busybox usleep 1 >/dev/null 2>&1; then
        exit 0
      fi
      exit 1
    """.trimIndent()
    val ok = root.exec(script, timeoutSec = 3).ok
    cachedUsleepSupport = ok
    return ok
  }

  private fun calibrateDelayFloorUs(): Int {
    val iterations = 100
    val script = """
      USLP=""
      if command -v toybox >/dev/null 2>&1 && toybox usleep 1 >/dev/null 2>&1; then
        USLP="toybox usleep"
      elif command -v usleep >/dev/null 2>&1; then
        USLP="usleep"
      elif command -v busybox >/dev/null 2>&1 && busybox usleep 1 >/dev/null 2>&1; then
        USLP="busybox usleep"
      fi
      i=0
      while [ ${'$'}i -lt $iterations ]; do
        if [ -n "${'$'}USLP" ]; then
          ${'$'}USLP 1000
        else
          sleep 0.01
        fi
        i=${'$'}((i+1))
      done
      echo "USLP=${'$'}USLP"
    """.trimIndent()
    val started = System.currentTimeMillis()
    val r = root.exec(script, timeoutSec = 6)
    val elapsedMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
    if (!r.ok) return 10_000
    val perIterMs = elapsedMs.toDouble() / iterations.toDouble()
    val floorUs = (perIterMs * 1000.0).roundToInt()
    val clamped = floorUs.coerceIn(1000, 50_000)
    log.log("kbd", "Estimated delay floor ${clamped}us (per-iter ${"%.2f".format(perIterMs)}ms)")
    return clamped
  }
}
