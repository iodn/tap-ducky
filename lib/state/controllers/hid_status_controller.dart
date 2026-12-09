import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../data/models/host_os.dart';
import '../../data/models/usb_restore_phase.dart';
import '../../data/services/platform_gadget_service.dart';
import '../providers.dart';
import 'advanced_settings_controller.dart';
import 'storage_loot_controller.dart';

class HidStatus {
  const HidStatus({
    this.isInitializing = false,
    this.externalSession = false,
    required this.rootAvailable,
    required this.hidSupported,
    required this.deviceConnected,
    required this.sessionArmed,
    this.activeProfileId,
    this.activeProfileType,
    this.message,
    this.udcList = const <String>[],
    this.keyboardWriterReady = false,
    this.mouseWriterReady = false,
    this.udcState,
    this.hostConfigurationRequestCount = 0,
    this.gadgetBound = false,
    this.prepared = false,
    this.usbRestoring = false,
    this.usbRestorePhase = UsbRestorePhase.idle,
    this.pcConnected = false,
    this.inferredHostOs = HostOs.unknown,
    this.hostOsDetectionAvailable = false,
    this.hostOsDetecting = false,
    this.transport = 'usb',
    this.bleSupported = false,
    this.bleEnabled = false,
    this.blePermissionGranted = false,
    this.bleAdvertising = false,
    this.bleConnected = false,
    this.bleBonded = false,
    this.bleDeviceName,
    this.bleError,
  });

  final bool isInitializing;
  final bool externalSession;
  final bool rootAvailable;
  final bool hidSupported;
  final bool deviceConnected;
  final bool sessionArmed;
  final String? activeProfileId;
  final String? activeProfileType;
  final String? message;
  final List<String> udcList;
  final bool keyboardWriterReady;
  final bool mouseWriterReady;
  final String? udcState;
  final int hostConfigurationRequestCount;
  final bool gadgetBound;
  final bool prepared;
  final bool usbRestoring;
  final UsbRestorePhase usbRestorePhase;
  final bool pcConnected;
  final HostOs inferredHostOs;
  final bool hostOsDetectionAvailable;
  final bool hostOsDetecting;
  final String transport;
  final bool bleSupported;
  final bool bleEnabled;
  final bool blePermissionGranted;
  final bool bleAdvertising;
  final bool bleConnected;
  final bool bleBonded;
  final String? bleDeviceName;
  final String? bleError;

  bool get isBleActive =>
      sessionArmed && (transport == 'ble' || activeProfileType == 'ble_hid');

  bool get bleReady => bleConnected && keyboardWriterReady;

  bool get isDetectingHostOs =>
      hostOsDetecting ||
      (sessionArmed &&
          gadgetBound &&
          hostOsDetectionAvailable &&
          (udcState == 'default' || udcState == 'addressed'));

  HidStatus copyWith({
    bool? isInitializing,
    bool? externalSession,
    bool? rootAvailable,
    bool? hidSupported,
    bool? deviceConnected,
    bool? sessionArmed,
    String? activeProfileId,
    String? activeProfileType,
    String? message,
    List<String>? udcList,
    bool? keyboardWriterReady,
    bool? mouseWriterReady,
    String? udcState,
    int? hostConfigurationRequestCount,
    bool? gadgetBound,
    bool? prepared,
    bool? usbRestoring,
    UsbRestorePhase? usbRestorePhase,
    bool? pcConnected,
    HostOs? inferredHostOs,
    bool? hostOsDetectionAvailable,
    bool? hostOsDetecting,
    String? transport,
    bool? bleSupported,
    bool? bleEnabled,
    bool? blePermissionGranted,
    bool? bleAdvertising,
    bool? bleConnected,
    bool? bleBonded,
    String? bleDeviceName,
    String? bleError,
  }) {
    return HidStatus(
      isInitializing: isInitializing ?? this.isInitializing,
      externalSession: externalSession ?? this.externalSession,
      rootAvailable: rootAvailable ?? this.rootAvailable,
      hidSupported: hidSupported ?? this.hidSupported,
      deviceConnected: deviceConnected ?? this.deviceConnected,
      sessionArmed: sessionArmed ?? this.sessionArmed,
      activeProfileId: activeProfileId ?? this.activeProfileId,
      activeProfileType: activeProfileType ?? this.activeProfileType,
      message: message ?? this.message,
      udcList: udcList ?? this.udcList,
      keyboardWriterReady: keyboardWriterReady ?? this.keyboardWriterReady,
      mouseWriterReady: mouseWriterReady ?? this.mouseWriterReady,
      udcState: udcState ?? this.udcState,
      hostConfigurationRequestCount:
          hostConfigurationRequestCount ?? this.hostConfigurationRequestCount,
      gadgetBound: gadgetBound ?? this.gadgetBound,
      prepared: prepared ?? this.prepared,
      usbRestoring: usbRestoring ?? this.usbRestoring,
      usbRestorePhase: usbRestorePhase ?? this.usbRestorePhase,
      pcConnected: pcConnected ?? this.pcConnected,
      inferredHostOs: inferredHostOs ?? this.inferredHostOs,
      hostOsDetectionAvailable:
          hostOsDetectionAvailable ?? this.hostOsDetectionAvailable,
      hostOsDetecting: hostOsDetecting ?? this.hostOsDetecting,
      transport: transport ?? this.transport,
      bleSupported: bleSupported ?? this.bleSupported,
      bleEnabled: bleEnabled ?? this.bleEnabled,
      blePermissionGranted: blePermissionGranted ?? this.blePermissionGranted,
      bleAdvertising: bleAdvertising ?? this.bleAdvertising,
      bleConnected: bleConnected ?? this.bleConnected,
      bleBonded: bleBonded ?? this.bleBonded,
      bleDeviceName: bleDeviceName ?? this.bleDeviceName,
      bleError: bleError ?? this.bleError,
    );
  }

  factory HidStatus.fromGadgetStatus(
    GadgetStatus gs, {
    bool isInitializing = false,
  }) {
    return HidStatus(
      isInitializing: isInitializing,
      externalSession: gs.state == 'EXTERNAL',
      rootAvailable: gs.rootAvailable,
      hidSupported: gs.supportAvailable,
      deviceConnected: gs.deviceConnected,
      pcConnected: gs.pcConnected ?? gs.deviceConnected,
      inferredHostOs: HostOs.fromName(gs.inferredHostOs),
      hostOsDetectionAvailable: gs.hostOsDetectionAvailable,
      hostOsDetecting: gs.hostOsDetecting,
      sessionArmed: gs.isActive,
      activeProfileId: gs.activeProfileId,
      activeProfileType: gs.activeRoleType,
      message: gs.message,
      udcList: gs.udcList,
      keyboardWriterReady: gs.keyboardWriterReady,
      mouseWriterReady: gs.mouseWriterReady,
      udcState: gs.udcState,
      hostConfigurationRequestCount: gs.hostConfigurationRequestCount,
      gadgetBound: gs.gadgetBound,
      prepared: gs.prepared,
      transport: gs.transport,
      bleSupported: gs.bleSupported,
      bleEnabled: gs.bleEnabled,
      blePermissionGranted: gs.blePermissionGranted,
      bleAdvertising: gs.bleAdvertising,
      bleConnected: gs.bleConnected,
      bleBonded: gs.bleBonded,
      bleDeviceName: gs.bleDeviceName,
      bleError: gs.bleError,
      usbRestoring: gs.state == 'RESTORING',
      usbRestorePhase: UsbRestorePhase.fromStatus(
        gs.usbRestorePhase,
        state: gs.state,
      ),
    );
  }
}

final hidStatusProvider = StreamProvider<HidStatus>((ref) async* {
  final service = ref.watch(platformGadgetServiceProvider);
  try {
    final initial = await service.getStatus();
    yield HidStatus.fromGadgetStatus(initial);
  } catch (_) {
    yield const HidStatus(
      isInitializing: false,
      rootAvailable: false,
      hidSupported: false,
      deviceConnected: false,
      sessionArmed: false,
    );
  }

  await for (final statusMap in service.statusStream) {
    final gs = GadgetStatus.fromMap(statusMap);
    yield HidStatus.fromGadgetStatus(gs);
  }
});

final hidStatusControllerProvider =
    NotifierProvider<HidStatusController, HidStatus>(HidStatusController.new);

class HidStatusController extends Notifier<HidStatus> {
  ProviderSubscription<AsyncValue<HidStatus>>? _sub;

  @override
  HidStatus build() {
    ref.onDispose(() {
      _sub?.close();
    });

    _sub = ref.listen<AsyncValue<HidStatus>>(hidStatusProvider, (prev, next) {
      next.whenData((status) {
        state = status.copyWith(isInitializing: false);
      });
    });

    final initial = ref.read(hidStatusProvider);
    return initial.when(
      data: (s) => s.copyWith(isInitializing: false),
      loading: () => const HidStatus(
        isInitializing: true,
        rootAvailable: false,
        hidSupported: false,
        deviceConnected: false,
        sessionArmed: false,
      ),
      error: (_, __) => const HidStatus(
        isInitializing: false,
        rootAvailable: false,
        hidSupported: false,
        deviceConnected: false,
        sessionArmed: false,
      ),
    );
  }

  Future<void> activateKeyboard() async {
    final service = ref.read(platformGadgetServiceProvider);
    final advSettings = ref.read(advancedSettingsControllerProvider).value;
    final vid = _parseHexId(advSettings?.defaultVid ?? '0x1D6B', 0x1d6b);
    final pid = _parseHexId(advSettings?.defaultPid ?? '0x0104', 0x0104);
    final preferredUdc = _preferredUdcOrNull(advSettings?.preferredUdc);
    final manufacturer = _nonEmpty(advSettings?.defaultManufacturer);
    final product = _nonEmpty(advSettings?.defaultProduct);

    final profile = GadgetProfile.keyboard(
      id: 'kbd_${DateTime.now().millisecondsSinceEpoch}',
      name: 'TapDucky Keyboard',
      vendorId: vid,
      productId: pid,
      manufacturer: manufacturer ?? 'TapDucky',
      product: product ?? 'TapDucky Keyboard',
      preferredUdc: preferredUdc,
    );

    await service.activateProfile(profile);
    ref.invalidate(storageLootControllerProvider);
  }

  Future<void> activateMouse() async {
    final service = ref.read(platformGadgetServiceProvider);
    final advSettings = ref.read(advancedSettingsControllerProvider).value;
    final vid = _parseHexId(advSettings?.defaultVid ?? '0x1D6B', 0x1d6b);
    final pid = _parseHexId(advSettings?.defaultPid ?? '0x0104', 0x0104);
    final preferredUdc = _preferredUdcOrNull(advSettings?.preferredUdc);
    final manufacturer = _nonEmpty(advSettings?.defaultManufacturer);
    final product = _nonEmpty(advSettings?.defaultProduct);

    final profile = GadgetProfile.mouse(
      id: 'mouse_${DateTime.now().millisecondsSinceEpoch}',
      name: 'TapDucky Mouse',
      vendorId: vid,
      productId: pid,
      manufacturer: manufacturer ?? 'TapDucky',
      product: product ?? 'TapDucky Mouse',
      preferredUdc: preferredUdc,
    );

    await service.activateProfile(profile);
    ref.invalidate(storageLootControllerProvider);
  }

  Future<void> activateComposite() async {
    final service = ref.read(platformGadgetServiceProvider);
    final advSettings = ref.read(advancedSettingsControllerProvider).value;
    final vid = _parseHexId(advSettings?.defaultVid ?? '0x1D6B', 0x1d6b);
    final pid = _parseHexId(advSettings?.defaultPid ?? '0x0104', 0x0104);
    final preferredUdc = _preferredUdcOrNull(advSettings?.preferredUdc);
    final manufacturer = _nonEmpty(advSettings?.defaultManufacturer);
    final product = _nonEmpty(advSettings?.defaultProduct);

    final profile = GadgetProfile.composite(
      id: 'comp_${DateTime.now().millisecondsSinceEpoch}',
      name: 'TapDucky Composite',
      vendorId: vid,
      productId: pid,
      manufacturer: manufacturer ?? 'TapDucky',
      product: product ?? 'TapDucky Composite',
      preferredUdc: preferredUdc,
    );

    await service.activateProfile(profile);
    ref.invalidate(storageLootControllerProvider);
  }

  Future<void> activateBle() async {
    final service = ref.read(platformGadgetServiceProvider);
    final preflight = await service.prepareBle();
    if (!preflight.ready) {
      state = state.copyWith(
        message: preflight.message ?? 'Bluetooth is not ready',
      );
      return;
    }
    await service.activateProfile(
      GadgetProfile.bluetooth(
        id: 'ble_${DateTime.now().millisecondsSinceEpoch}',
        name: 'TapDucky Bluetooth LE',
      ),
    );
    ref.invalidate(storageLootControllerProvider);
  }

  Future<void> deactivate() async {
    final service = ref.read(platformGadgetServiceProvider);
    await service.deactivate();
    // Deactivate folds host-written storage data back into the master image.
    ref.invalidate(storageLootControllerProvider);
  }

  Future<bool> isHostAttached() {
    return ref.read(platformGadgetServiceProvider).isHostAttached();
  }

  Future<void> panicStop() async {
    final service = ref.read(platformGadgetServiceProvider);
    await service.panicStop();
  }

  Future<void> retryOpenHidWriters() async {
    final service = ref.read(platformGadgetServiceProvider);
    await service.retryOpenHidWriters();
  }

  void toggleSessionArmed() {
    if (state.sessionArmed) {
      deactivate();
    } else {
      activateComposite();
    }
  }

  /// Arm the USB session, or disarm it when USB is already active. If the
  /// Bluetooth session is armed instead, switch to USB.
  Future<void> toggleUsbSessionArmed() async {
    if (state.sessionArmed) {
      final wasBle = state.isBleActive;
      await deactivate();
      if (!wasBle) return;
    }
    await activateComposite();
  }

  /// Arm the Bluetooth session, or disarm it when Bluetooth is already
  /// active. If the USB session is armed instead, switch to Bluetooth.
  Future<void> toggleBleSessionArmed() async {
    if (state.sessionArmed) {
      final wasBle = state.isBleActive;
      await deactivate();
      if (wasBle) return;
    }
    await activateBle();
  }

  void toggleDeviceConnected() {
    toggleSessionArmed();
  }

  int _parseHexId(String hex, int fallback) {
    try {
      final trimmed = hex.trim();
      if (trimmed.isEmpty) return fallback;
      final normalized = trimmed.toLowerCase();
      if (normalized.startsWith('0x')) {
        return int.parse(normalized.substring(2), radix: 16);
      } else {
        return int.parse(normalized, radix: 16);
      }
    } catch (_) {
      return fallback;
    }
  }

  String? _preferredUdcOrNull(String? raw) {
    final v = raw?.trim() ?? '';
    if (v.isEmpty) return null;
    if (v.toLowerCase() == 'auto') return null;
    return v;
  }

  String? _nonEmpty(String? raw) {
    final v = raw?.trim() ?? '';
    return v.isEmpty ? null : v;
  }
}
