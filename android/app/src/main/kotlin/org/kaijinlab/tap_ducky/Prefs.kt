package org.kaijinlab.tap_ducky

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

class Prefs(context: Context) {
  private val sp: SharedPreferences = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

  var activeProfileId: String?
    get() = sp.getString(KEY_ACTIVE_PROFILE_ID, null)
    set(value) {
      sp.edit().putString(KEY_ACTIVE_PROFILE_ID, value).apply()
    }

  var activeRoleType: String?
    get() = sp.getString(KEY_ACTIVE_ROLE_TYPE, null)
    set(value) {
      sp.edit().putString(KEY_ACTIVE_ROLE_TYPE, value).apply()
    }

  var activeGadgetDir: String?
    get() = sp.getString(KEY_ACTIVE_GADGET_DIR, null)
    set(value) {
      sp.edit().putString(KEY_ACTIVE_GADGET_DIR, value).apply()
    }

  var activeKeyboardDev: String?
    get() = sp.getString(KEY_ACTIVE_KBD_DEV, null)
    set(value) {
      sp.edit().putString(KEY_ACTIVE_KBD_DEV, value).apply()
    }

  var activeMouseDev: String?
    get() = sp.getString(KEY_ACTIVE_MOUSE_DEV, null)
    set(value) {
      sp.edit().putString(KEY_ACTIVE_MOUSE_DEV, value).apply()
    }

  var activeMediaDev: String?
    get() = sp.getString(KEY_ACTIVE_MEDIA_DEV, null)
    set(value) {
      sp.edit().putString(KEY_ACTIVE_MEDIA_DEV, value).apply()
    }

  /** Logical user intent. The USB gadget may stay bound while this is false. */
  var armed: Boolean
    get() = sp.getBoolean(KEY_ARMED, false)
    set(value) {
      val edit = sp.edit().putBoolean(KEY_ARMED, value)
      if (!value && pendingSeparateGadget) edit.commit() else edit.apply()
    }

  /** Role to use for a deferred first-time prepare. */
  var desiredRole: String?
    get() = sp.getString(KEY_DESIRED_ROLE, null)
    set(value) {
      sp.edit().putString(KEY_DESIRED_ROLE, value).apply()
    }

  /** Name advertised over Bluetooth LE; null uses the built-in default. */
  var bleAdvertisedName: String?
    get() = sp.getString(KEY_BLE_ADVERTISED_NAME, null)
    set(value) {
      sp.edit().putString(KEY_BLE_ADVERTISED_NAME, value).apply()
    }

  /** Version of the prepared HID layout. Older layouts must be re-prepared. */
  var preparedVersion: Int
    get() = sp.getInt(KEY_PREPARED_VERSION, 0)
    set(value) {
      sp.edit().putInt(KEY_PREPARED_VERSION, value).apply()
    }

  var prevSysUsbConfig: String?
    get() = sp.getString(KEY_PREV_SYS_USB_CONFIG, null)
    set(value) {
      sp.edit().putString(KEY_PREV_SYS_USB_CONFIG, value).apply()
    }

  var prevSysUsbState: String?
    get() = sp.getString(KEY_PREV_SYS_USB_STATE, null)
    set(value) {
      sp.edit().putString(KEY_PREV_SYS_USB_STATE, value).apply()
    }

  var prevSysUsbConfigfs: String?
    get() = sp.getString(KEY_PREV_SYS_USB_CONFIGFS, null)
    set(value) {
      sp.edit().putString(KEY_PREV_SYS_USB_CONFIGFS, value).apply()
    }

  var prevPersistSysUsbConfig: String?
    get() = sp.getString(KEY_PREV_PERSIST_SYS_USB_CONFIG, null)
    set(value) {
      sp.edit().putString(KEY_PREV_PERSIST_SYS_USB_CONFIG, value).apply()
    }

  var prevBoundGadgets: String?
    get() = sp.getString(KEY_PREV_BOUND_GADGETS, null)
    set(value) {
      sp.edit().putString(KEY_PREV_BOUND_GADGETS, value).apply()
    }

  val pendingGadgetDir: String?
    get() = sp.getString(KEY_PENDING_GADGET_DIR, null)

  val pendingSharedGadget: Boolean
    get() = sp.getBoolean(KEY_PENDING_SHARED_GADGET, false)

  /** Size used when TapDucky creates or formats the FAT16 storage image. */
  var storageImageSizeBytes: Long
    get() = sp.getLong(KEY_STORAGE_IMAGE_SIZE, StorageImage.DEFAULT_SIZE_BYTES)
      .coerceIn(StorageImage.MIN_SIZE_BYTES, StorageImage.MAX_SIZE_BYTES)
    set(value) {
      sp.edit()
        .putLong(
          KEY_STORAGE_IMAGE_SIZE,
          value.coerceIn(StorageImage.MIN_SIZE_BYTES, StorageImage.MAX_SIZE_BYTES),
        )
        .apply()
    }

  /** True while TapDucky's own mass-storage LUN may still be linked. */
  val storageLunAttached: Boolean
    get() = sp.getBoolean(KEY_STORAGE_LUN_ATTACHED, false)

  fun setStorageLunAttached(attached: Boolean) {
    sp.edit().putBoolean(KEY_STORAGE_LUN_ATTACHED, attached).apply()
  }

  /** True while ATTACKMODE OFF left the USB data lines disconnected. */
  val attackModeDetached: Boolean
    get() = sp.getBoolean(KEY_ATTACKMODE_DETACHED, false)

  fun setAttackModeDetached(detached: Boolean) {
    sp.edit().putBoolean(KEY_ATTACKMODE_DETACHED, detached).apply()
  }

  /** True while an ATTACKMODE identity spoof may still be applied. */
  val attackModeSpoofActive: Boolean
    get() = sp.getBoolean(KEY_ATTACKMODE_SPOOF_ACTIVE, false)

  /** Serialized session baseline needed to undo a persisted spoof. */
  val attackModeSpoofBaseline: String?
    get() = sp.getString(KEY_ATTACKMODE_SPOOF_BASELINE, null)

  fun setAttackModeSpoof(active: Boolean, baselineJson: String?) {
    val editor = sp.edit().putBoolean(KEY_ATTACKMODE_SPOOF_ACTIVE, active)
    if (baselineJson != null) {
      editor.putString(KEY_ATTACKMODE_SPOOF_BASELINE, baselineJson)
    } else {
      editor.remove(KEY_ATTACKMODE_SPOOF_BASELINE)
    }
    editor.apply()
  }

  val pendingSeparateGadget: Boolean
    get() = sp.getBoolean(KEY_PENDING_SEPARATE_GADGET, false)

  val separateStockDir: String?
    get() = sp.getString(KEY_SEPARATE_STOCK_DIR, null)

  val pendingProfileId: String?
    get() = sp.getString(KEY_PENDING_PROFILE_ID, null)

  val sharedController: String?
    get() = sp.getString(KEY_SHARED_CONTROLLER, null)

  val originalStockUdc: String?
    get() = sp.getString(KEY_ORIGINAL_STOCK_UDC, null)

  val originalStockLayout: String?
    get() = sp.getString(KEY_ORIGINAL_STOCK_LAYOUT, null)

  fun setSharedGadgetDir(gadgetDir: String, profileId: String, controller: String, originalUdc: String, layout: String): Boolean = sp.edit()
    .putString(KEY_PENDING_GADGET_DIR, gadgetDir)
    .putString(KEY_PENDING_PROFILE_ID, profileId)
    .putBoolean(KEY_PENDING_SHARED_GADGET, true)
    .remove(KEY_PENDING_SEPARATE_GADGET)
    .remove(KEY_SEPARATE_STOCK_DIR)
    .putString(KEY_SHARED_CONTROLLER, controller)
    .putString(KEY_ORIGINAL_STOCK_UDC, originalUdc)
    .putString(KEY_ORIGINAL_STOCK_LAYOUT, layout)
    .commit()

  fun setSeparateGadgetDir(gadgetDir: String, stockDir: String, profileId: String, controller: String, originalLayout: String): Boolean = sp.edit()
    .putString(KEY_PENDING_GADGET_DIR, gadgetDir)
    .putString(KEY_SEPARATE_STOCK_DIR, stockDir)
    .putString(KEY_PENDING_PROFILE_ID, profileId)
    .putBoolean(KEY_PENDING_SEPARATE_GADGET, true)
    .remove(KEY_PENDING_SHARED_GADGET)
    .putString(KEY_SHARED_CONTROLLER, controller)
    .putString(KEY_ORIGINAL_STOCK_UDC, originalLayout.lineSequence().firstOrNull { it.startsWith("UDC=") }?.substringAfter('='))
    .putString(KEY_ORIGINAL_STOCK_LAYOUT, originalLayout)
    .commit()

  var typingSpeedFactor: Float
    get() = sp.getFloat(KEY_TYPING_SPEED_FACTOR, 1.0f)
    set(value) {
      sp.edit().putFloat(KEY_TYPING_SPEED_FACTOR, value).apply()
    }

  var riskyFastMode: Boolean
    get() = sp.getBoolean(KEY_RISKY_FAST_MODE, false)
    set(value) {
      sp.edit().putBoolean(KEY_RISKY_FAST_MODE, value).apply()
    }

  var lastExecutedScript: String?
    get() = sp.getString(KEY_LAST_EXECUTED_SCRIPT, null)
    set(value) {
      sp.edit().putString(KEY_LAST_EXECUTED_SCRIPT, value).apply()
    }

  fun setDialShortcutBindings(bindings: List<DialShortcutBinding>) {
    val arr = JSONArray()
    for (b in bindings) {
      val obj = JSONObject()
      obj.put("code", b.code)
      obj.put("enabled", b.enabled)
      obj.put("mode", b.mode)
      obj.put("script", b.script ?: "")
      obj.put("name", b.name ?: "")
      arr.put(obj)
    }
    sp.edit().putString(KEY_DIAL_SHORTCUT_BINDINGS, arr.toString()).apply()
  }

  fun getDialShortcutBindings(): List<DialShortcutBinding> {
    val raw = sp.getString(KEY_DIAL_SHORTCUT_BINDINGS, null) ?: return emptyList()
    return try {
      val arr = JSONArray(raw)
      val out = ArrayList<DialShortcutBinding>(arr.length())
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val code = obj.optString("code", "").trim()
        if (code.isEmpty()) continue
        val enabled = obj.optBoolean("enabled", false)
        val mode = obj.optString("mode", "last")
        val script = obj.optString("script", "").takeIf { it.isNotBlank() }
        val name = obj.optString("name", "").takeIf { it.isNotBlank() }
        out.add(DialShortcutBinding(code, enabled, mode, script, name))
      }
      out
    } catch (_: Throwable) {
      emptyList()
    }
  }

  fun setActive(
    profileId: String,
    roleType: String,
    gadgetDir: String,
    keyboardDev: String?,
    mouseDev: String?,
    mediaDev: String?,
  ) {
    sp.edit()
      .putString(KEY_ACTIVE_PROFILE_ID, profileId)
      .putString(KEY_ACTIVE_ROLE_TYPE, roleType)
      .putString(KEY_ACTIVE_GADGET_DIR, gadgetDir)
      .putString(KEY_ACTIVE_KBD_DEV, keyboardDev)
      .putString(KEY_ACTIVE_MOUSE_DEV, mouseDev)
      .putString(KEY_ACTIVE_MEDIA_DEV, mediaDev)
      .apply()
  }

  fun clearActive() {
    sp.edit()
      .remove(KEY_ACTIVE_PROFILE_ID)
      .remove(KEY_ACTIVE_ROLE_TYPE)
      .remove(KEY_ACTIVE_GADGET_DIR)
      .remove(KEY_ACTIVE_KBD_DEV)
      .remove(KEY_ACTIVE_MOUSE_DEV)
      .remove(KEY_ACTIVE_MEDIA_DEV)
      .apply()
  }

  fun setUsbSnapshot(
    sysUsbConfig: String?,
    sysUsbState: String?,
    sysUsbConfigfs: String?,
    persistSysUsbConfig: String?,
    boundGadgets: String?,
    gadgetDir: String,
    profileId: String,
  ): Boolean {
    return sp.edit()
      .putString(KEY_PREV_SYS_USB_CONFIG, sysUsbConfig)
      .putString(KEY_PREV_SYS_USB_STATE, sysUsbState)
      .putString(KEY_PREV_SYS_USB_CONFIGFS, sysUsbConfigfs)
      .putString(KEY_PREV_PERSIST_SYS_USB_CONFIG, persistSysUsbConfig)
      .putString(KEY_PREV_BOUND_GADGETS, boundGadgets)
      .putString(KEY_PENDING_GADGET_DIR, gadgetDir)
      .putString(KEY_PENDING_PROFILE_ID, profileId)
      .remove(KEY_PENDING_SHARED_GADGET)
      .remove(KEY_PENDING_SEPARATE_GADGET)
      .remove(KEY_SEPARATE_STOCK_DIR)
      .commit()
  }

  fun clearUsbSnapshot() {
    sp.edit()
      .remove(KEY_PREV_SYS_USB_CONFIG)
      .remove(KEY_PREV_SYS_USB_STATE)
      .remove(KEY_PREV_SYS_USB_CONFIGFS)
      .remove(KEY_PREV_PERSIST_SYS_USB_CONFIG)
      .remove(KEY_PREV_BOUND_GADGETS)
      .remove(KEY_PENDING_GADGET_DIR)
      .remove(KEY_PENDING_PROFILE_ID)
      .remove(KEY_PENDING_SHARED_GADGET)
      .remove(KEY_PENDING_SEPARATE_GADGET)
      .remove(KEY_SEPARATE_STOCK_DIR)
      .remove(KEY_SHARED_CONTROLLER)
      .remove(KEY_ORIGINAL_STOCK_UDC)
      .remove(KEY_ORIGINAL_STOCK_LAYOUT)
      .apply()
  }

  /**
   * Drop all stale physical-session metadata after a probe proves no TapDucky
   * artifacts are present. Never touches configfs or the USB controller.
   */
  fun clearSessionArtifacts() {
    sp.edit()
      .remove(KEY_ACTIVE_PROFILE_ID)
      .remove(KEY_ACTIVE_ROLE_TYPE)
      .remove(KEY_ACTIVE_GADGET_DIR)
      .remove(KEY_ACTIVE_KBD_DEV)
      .remove(KEY_ACTIVE_MOUSE_DEV)
      .remove(KEY_ACTIVE_MEDIA_DEV)
      .remove(KEY_PREV_SYS_USB_CONFIG)
      .remove(KEY_PREV_SYS_USB_STATE)
      .remove(KEY_PREV_SYS_USB_CONFIGFS)
      .remove(KEY_PREV_PERSIST_SYS_USB_CONFIG)
      .remove(KEY_PREV_BOUND_GADGETS)
      .remove(KEY_PENDING_GADGET_DIR)
      .remove(KEY_PENDING_PROFILE_ID)
      .remove(KEY_PENDING_SHARED_GADGET)
      .remove(KEY_PENDING_SEPARATE_GADGET)
      .remove(KEY_SEPARATE_STOCK_DIR)
      .remove(KEY_SHARED_CONTROLLER)
      .remove(KEY_ORIGINAL_STOCK_UDC)
      .remove(KEY_ORIGINAL_STOCK_LAYOUT)
      .remove(KEY_PREPARED_VERSION)
      .apply()
  }

  companion object {
    private const val NAME = "gadgetfs_prefs"
    private const val KEY_ACTIVE_PROFILE_ID = "active_profile_id"
    private const val KEY_PENDING_PROFILE_ID = "pending_profile_id"
    private const val KEY_SHARED_CONTROLLER = "shared_controller"
    private const val KEY_STORAGE_LUN_ATTACHED = "storage_lun_attached"
    private const val KEY_STORAGE_IMAGE_SIZE = "storage_image_size_bytes"
    private const val KEY_ATTACKMODE_DETACHED = "attackmode_detached"
    private const val KEY_ATTACKMODE_SPOOF_ACTIVE = "attackmode_spoof_active"
    private const val KEY_ATTACKMODE_SPOOF_BASELINE = "attackmode_spoof_baseline"
    private const val KEY_ORIGINAL_STOCK_UDC = "original_stock_udc"
    private const val KEY_ORIGINAL_STOCK_LAYOUT = "original_stock_layout"
    private const val KEY_ACTIVE_ROLE_TYPE = "active_role_type"
    private const val KEY_ACTIVE_GADGET_DIR = "active_gadget_dir"
    private const val KEY_ACTIVE_KBD_DEV = "active_keyboard_dev"
    private const val KEY_ACTIVE_MOUSE_DEV = "active_mouse_dev"
    private const val KEY_ACTIVE_MEDIA_DEV = "active_media_dev"
    private const val KEY_ARMED = "armed"
    private const val KEY_DESIRED_ROLE = "desired_role"
    private const val KEY_BLE_ADVERTISED_NAME = "ble_advertised_name"
    private const val KEY_PREPARED_VERSION = "prepared_version"
    private const val KEY_PREV_SYS_USB_CONFIG = "prev_sys_usb_config"
    private const val KEY_PREV_SYS_USB_STATE = "prev_sys_usb_state"
    private const val KEY_PREV_SYS_USB_CONFIGFS = "prev_sys_usb_configfs"
    private const val KEY_PREV_PERSIST_SYS_USB_CONFIG = "prev_persist_sys_usb_config"
    private const val KEY_PREV_BOUND_GADGETS = "prev_bound_gadgets"
    private const val KEY_PENDING_GADGET_DIR = "pending_gadget_dir"
    private const val KEY_PENDING_SHARED_GADGET = "pending_shared_gadget"
    private const val KEY_PENDING_SEPARATE_GADGET = "pending_separate_gadget"
    private const val KEY_SEPARATE_STOCK_DIR = "separate_stock_dir"
    private const val KEY_TYPING_SPEED_FACTOR = "typing_speed_factor"
    private const val KEY_RISKY_FAST_MODE = "risky_fast_mode"
    private const val KEY_DIAL_SHORTCUT_BINDINGS = "dial_shortcut_bindings"
    private const val KEY_LAST_EXECUTED_SCRIPT = "last_executed_script"
  }
}

data class DialShortcutBinding(
  val code: String,
  val enabled: Boolean,
  val mode: String,
  val script: String?,
  val name: String?,
)
