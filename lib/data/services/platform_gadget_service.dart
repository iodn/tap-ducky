import 'dart:async';

import 'package:flutter/services.dart';

import '../models/advanced_settings.dart';
import '../models/app_settings.dart';
import 'ducky_script_validator.dart';

class KeyboardLayoutInfo {
  const KeyboardLayoutInfo({required this.id, required this.name});

  final int id;
  final String name;

  String get code {
    final fromId = _codeForBackendId(id);
    if (fromId != null) return fromId;

    final n = name.trim();
    if (n.isEmpty) return '';
    final first = n.split(RegExp(r'[\s(]+')).first;
    return AdvancedSettings.normalizeKeyboardLayoutId(first);
  }

  static String? _codeForBackendId(int id) {
    for (final opt in AdvancedSettings.supportedKeyboardLayouts) {
      if (opt.backendId == id) return opt.id;
    }
    return null;
  }

  static KeyboardLayoutInfo fromMap(Map<String, dynamic> m) {
    final idRaw = m['id'];
    final id = (idRaw is num)
        ? idRaw.toInt()
        : int.tryParse(idRaw?.toString() ?? '') ?? 0;
    final name = (m['name'] ?? '').toString();
    return KeyboardLayoutInfo(id: id, name: name);
  }
}

class GadgetProfile {
  const GadgetProfile({
    required this.id,
    required this.name,
    required this.roleType,
    required this.vendorId,
    required this.productId,
    required this.manufacturer,
    required this.product,
    required this.serialNumber,
    required this.maxPowerMa,
    this.preferredUdc,
  });

  final String id;
  final String name;
  final String roleType;
  final int vendorId;
  final int productId;
  final String manufacturer;
  final String product;
  final String serialNumber;
  final int maxPowerMa;
  final String? preferredUdc;

  Map<String, dynamic> toMap() => {
    'id': id,
    'name': name,
    'roleType': roleType,
    'manufacturer': manufacturer,
    'product': product,
    'serialNumber': serialNumber,
    'vendorId': vendorId,
    'productId': productId,
    'maxPowerMa': maxPowerMa,
    if (preferredUdc != null && preferredUdc!.trim().isNotEmpty)
      'preferredUdc': preferredUdc!.trim(),
  };

  factory GadgetProfile.keyboard({
    required String id,
    required String name,
    required int vendorId,
    required int productId,
    String manufacturer = 'TapDucky',
    String product = 'TapDucky Keyboard',
    String serialNumber = 'TDK-001',
    int maxPowerMa = 250,
    String? preferredUdc,
  }) {
    return GadgetProfile(
      id: id,
      name: name,
      roleType: 'keyboard',
      vendorId: vendorId,
      productId: productId,
      manufacturer: manufacturer,
      product: product,
      serialNumber: serialNumber,
      maxPowerMa: maxPowerMa,
      preferredUdc: preferredUdc,
    );
  }

  factory GadgetProfile.mouse({
    required String id,
    required String name,
    required int vendorId,
    required int productId,
    String manufacturer = 'TapDucky',
    String product = 'TapDucky Mouse',
    String serialNumber = 'TDM-001',
    int maxPowerMa = 250,
    String? preferredUdc,
  }) {
    return GadgetProfile(
      id: id,
      name: name,
      roleType: 'mouse',
      vendorId: vendorId,
      productId: productId,
      manufacturer: manufacturer,
      product: product,
      serialNumber: serialNumber,
      maxPowerMa: maxPowerMa,
      preferredUdc: preferredUdc,
    );
  }

  factory GadgetProfile.composite({
    required String id,
    required String name,
    required int vendorId,
    required int productId,
    String manufacturer = 'TapDucky',
    String product = 'TapDucky Composite',
    String serialNumber = 'TDC-001',
    int maxPowerMa = 250,
    String? preferredUdc,
  }) {
    return GadgetProfile(
      id: id,
      name: name,
      roleType: 'composite',
      vendorId: vendorId,
      productId: productId,
      manufacturer: manufacturer,
      product: product,
      serialNumber: serialNumber,
      maxPowerMa: maxPowerMa,
      preferredUdc: preferredUdc,
    );
  }

  factory GadgetProfile.bluetooth({
    required String id,
    required String name,
    String manufacturer = 'TapDucky',
    String product = 'TapDucky Bluetooth LE',
    String serialNumber = 'TDB-001',
  }) {
    return GadgetProfile(
      id: id,
      name: name,
      roleType: 'ble_hid',
      vendorId: 0,
      productId: 0,
      manufacturer: manufacturer,
      product: product,
      serialNumber: serialNumber,
      maxPowerMa: 0,
    );
  }
}

class GadgetStatus {
  const GadgetStatus({
    required this.rootAvailable,
    required this.supportAvailable,
    required this.deviceConnected,
    required this.isActive,
    required this.state,
    this.activeProfileId,
    this.activeRoleType,
    this.message,
    this.udcList = const <String>[],
    this.keyboardWriterReady = false,
    this.mouseWriterReady = false,
    this.udcState,
    this.hostConfigurationRequestCount = 0,
    this.desiredArmed = false,
    this.gadgetBound = false,
    this.prepared = false,
    this.pcConnected,
    this.inferredHostOs,
    this.hostOsDetectionAvailable = false,
    this.hostOsDetecting = false,
    this.usbRestorePhase,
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

  final bool rootAvailable;
  final bool supportAvailable;
  final bool deviceConnected;
  final bool isActive;
  final String state;
  final String? activeProfileId;
  final String? activeRoleType;
  final String? message;
  final List<String> udcList;
  final bool keyboardWriterReady;
  final bool mouseWriterReady;
  final String? udcState;
  final int hostConfigurationRequestCount;
  final bool desiredArmed;
  final bool gadgetBound;
  final bool prepared;
  final bool? pcConnected;
  final String? inferredHostOs;
  final bool hostOsDetectionAvailable;
  final bool hostOsDetecting;
  final String? usbRestorePhase;
  final String transport;
  final bool bleSupported;
  final bool bleEnabled;
  final bool blePermissionGranted;
  final bool bleAdvertising;
  final bool bleConnected;
  final bool bleBonded;
  final String? bleDeviceName;
  final String? bleError;

  Map<String, dynamic> toMap() => {
    'rootAvailable': rootAvailable,
    'supportAvailable': supportAvailable,
    'deviceConnected': deviceConnected,
    if (pcConnected != null) 'pcConnected': pcConnected,
    if (inferredHostOs != null) 'inferredHostOs': inferredHostOs,
    'hostOsDetectionAvailable': hostOsDetectionAvailable,
    'hostOsDetecting': hostOsDetecting,
    if (usbRestorePhase != null) 'usbRestorePhase': usbRestorePhase,
    'isActive': isActive,
    'state': state,
    'activeProfileId': activeProfileId,
    'activeRoleType': activeRoleType,
    'message': message,
    'udcList': udcList,
    'keyboardWriterReady': keyboardWriterReady,
    'mouseWriterReady': mouseWriterReady,
    'udcState': udcState,
    'hostConfigurationRequestCount': hostConfigurationRequestCount,
    'desiredArmed': desiredArmed,
    'gadgetBound': gadgetBound,
    'prepared': prepared,
    'transport': transport,
    'bleSupported': bleSupported,
    'bleEnabled': bleEnabled,
    'blePermissionGranted': blePermissionGranted,
    'bleAdvertising': bleAdvertising,
    'bleConnected': bleConnected,
    'bleBonded': bleBonded,
    if (bleDeviceName != null) 'bleDeviceName': bleDeviceName,
    if (bleError != null) 'bleError': bleError,
  };

  factory GadgetStatus.fromMap(Map<String, dynamic> m) {
    bool b(String k, {bool d = false}) {
      final v = m[k];
      if (v is bool) return v;
      final s = v?.toString().toLowerCase().trim();
      if (s == 'true' || s == '1' || s == 'yes') return true;
      if (s == 'false' || s == '0' || s == 'no') return false;
      return d;
    }

    int i(String k, {int d = 0}) {
      final v = m[k];
      if (v is num) return v.toInt();
      return int.tryParse(v?.toString() ?? '') ?? d;
    }

    List<String> list(String k) {
      final v = m[k];
      if (v is List) return v.map((e) => e.toString()).toList();
      return const <String>[];
    }

    final rawState = (m['state'] ?? '').toString().trim();
    final normalizedState = rawState.isEmpty ? '' : rawState.toUpperCase();
    final activeFromState = normalizedState == 'ACTIVE';
    final hasIsActive = m.containsKey('isActive');
    final rawIsActive = hasIsActive ? b('isActive') : activeFromState;
    final desiredArmed = m.containsKey('desiredArmed')
        ? b('desiredArmed')
        : rawIsActive;
    final isActive = desiredArmed;
    final state = normalizedState.isNotEmpty
        ? normalizedState
        : (isActive ? 'ACTIVE' : 'IDLE');

    return GadgetStatus(
      rootAvailable: b('rootAvailable'),
      supportAvailable: b('supportAvailable'),
      deviceConnected: b('deviceConnected'),
      pcConnected: m.containsKey('pcConnected') ? b('pcConnected') : null,
      inferredHostOs: m['inferredHostOs']?.toString(),
      hostOsDetectionAvailable: b('hostOsDetectionAvailable'),
      hostOsDetecting: b('hostOsDetecting'),
      usbRestorePhase: m['usbRestorePhase']?.toString(),
      isActive: isActive,
      state: state,
      activeProfileId: m['activeProfileId']?.toString(),
      activeRoleType: m['activeRoleType']?.toString(),
      message: m['message']?.toString(),
      udcList: list('udcList'),
      keyboardWriterReady: b('keyboardWriterReady'),
      mouseWriterReady: b('mouseWriterReady'),
      udcState: m['udcState']?.toString(),
      hostConfigurationRequestCount: i('hostConfigurationRequestCount'),
      desiredArmed: desiredArmed,
      gadgetBound: b('gadgetBound'),
      prepared: b('prepared'),
      transport: m['transport']?.toString() ?? 'usb',
      bleSupported: b('bleSupported'),
      bleEnabled: b('bleEnabled'),
      blePermissionGranted: b('blePermissionGranted'),
      bleAdvertising: b('bleAdvertising'),
      bleConnected: b('bleConnected'),
      bleBonded: b('bleBonded'),
      bleDeviceName: m['bleDeviceName']?.toString(),
      bleError: m['bleError']?.toString(),
    );
  }
}

class BlePreflight {
  const BlePreflight({
    required this.supported,
    required this.enabled,
    required this.granted,
    required this.ready,
    this.message,
  });

  const BlePreflight.unavailable([this.message])
    : supported = false,
      enabled = false,
      granted = false,
      ready = false;

  final bool supported;
  final bool enabled;
  final bool granted;
  final bool ready;
  final String? message;

  factory BlePreflight.fromMap(Map<dynamic, dynamic> map) {
    bool readBool(String key) {
      final value = map[key];
      if (value is bool) return value;
      final text = value?.toString().toLowerCase();
      return text == 'true' || text == '1';
    }

    return BlePreflight(
      supported: readBool('supported'),
      enabled: readBool('enabled'),
      granted: readBool('granted'),
      ready: readBool('ready'),
      message: map['message']?.toString(),
    );
  }
}

class PlatformGadgetService {
  static const MethodChannel _methods = MethodChannel(
    'org.kaijinlab.tap_ducky/gadget',
  );
  static const EventChannel _logsChannel = EventChannel(
    'org.kaijinlab.tap_ducky/gadget_logs',
  );
  static const EventChannel _statusChannel = EventChannel(
    'org.kaijinlab.tap_ducky/gadget_status',
  );
  static const EventChannel _execChannel = EventChannel(
    'org.kaijinlab.tap_ducky/gadget_exec',
  );

  late final Stream<Map<String, dynamic>> logsStream = _logsChannel
      .receiveBroadcastStream()
      .map(_asMap)
      .asBroadcastStream();

  late final Stream<Map<String, dynamic>> statusStream = _statusChannel
      .receiveBroadcastStream()
      .map(_asMap)
      .asBroadcastStream();

  late final Stream<Map<String, dynamic>> execStream = _execChannel
      .receiveBroadcastStream()
      .map(_asMap)
      .asBroadcastStream();

  Future<bool> checkRoot() async {
    final v = await _methods.invokeMethod<dynamic>('checkRoot');
    if (v is bool) return v;
    return v?.toString().toLowerCase() == 'true';
  }

  Future<bool> checkSupport() async {
    final v = await _methods.invokeMethod<dynamic>('checkSupport');
    if (v is bool) return v;
    return v?.toString().toLowerCase() == 'true';
  }

  Future<BlePreflight> prepareBle() async {
    try {
      final value = await _methods.invokeMethod<dynamic>('prepareBle');
      if (value is Map) return BlePreflight.fromMap(value);
    } on MissingPluginException {
      return const BlePreflight.unavailable(
        'Bluetooth is only available on Android.',
      );
    } on PlatformException catch (error) {
      return BlePreflight.unavailable(
        error.message ?? 'Could not prepare Bluetooth.',
      );
    }
    return const BlePreflight.unavailable('Could not prepare Bluetooth.');
  }

  Future<List<String>> listUdcs() async {
    final v = await _methods.invokeMethod<dynamic>('listUdcs');
    if (v is List) return v.map((e) => e.toString()).toList();
    return const <String>[];
  }

  Future<GadgetStatus> getStatus() async {
    final v = await _methods.invokeMethod<dynamic>('getStatus');
    if (v is Map) {
      final m = _asMap(v);
      return GadgetStatus.fromMap(m);
    }
    return const GadgetStatus(
      rootAvailable: false,
      supportAvailable: false,
      deviceConnected: false,
      isActive: false,
      state: 'IDLE',
    );
  }

  Future<bool> isHostAttached() async {
    final v = await _methods.invokeMethod<dynamic>('isHostAttached');
    if (v is bool) return v;
    return v?.toString().toLowerCase() == 'true';
  }

  Future<Map<String, dynamic>> getDiagnostics() async {
    final v = await _methods.invokeMethod<dynamic>('getDiagnostics');
    if (v is Map) return _asMap(v);
    return <String, dynamic>{'value': v};
  }

  Future<List<KeyboardLayoutInfo>> getKeyboardLayouts() async {
    final v = await _methods.invokeMethod<dynamic>('getKeyboardLayouts');
    if (v is List) {
      return v
          .whereType<Map>()
          .map((e) => e.cast<String, dynamic>())
          .map(KeyboardLayoutInfo.fromMap)
          .toList();
    }
    return const <KeyboardLayoutInfo>[];
  }

  Future<void> setKeyboardLayout(int layoutId) async {
    await _methods.invokeMethod<void>('setKeyboardLayout', layoutId);
  }

  Future<void> setBleAdvertisedName(String name) async {
    await _methods.invokeMethod<void>('setBleAdvertisedName', name);
  }

  Future<bool> isNotificationListenerEnabled() async {
    try {
      return await _methods.invokeMethod<bool>(
            'isNotificationListenerEnabled',
          ) ??
          false;
    } catch (_) {
      return false;
    }
  }

  Future<void> openNotificationListenerSettings() async {
    await _methods.invokeMethod<void>('openNotificationListenerSettings');
  }

  Future<int> resolveKeyboardLayoutId(String codeOrId) async {
    final raw = codeOrId.trim();
    if (raw.isEmpty) return 0;
    final asInt = int.tryParse(raw);
    if (asInt != null) return asInt;

    final code = AdvancedSettings.normalizeKeyboardLayoutId(raw);
    final layouts = await getKeyboardLayouts();
    if (layouts.isEmpty) {
      return AdvancedSettings.supportedKeyboardLayouts
          .firstWhere(
            (opt) => opt.id == code,
            orElse: () => AdvancedSettings.supportedKeyboardLayouts.first,
          )
          .backendId;
    }

    for (final l in layouts) {
      if (l.code == code) return l.id;
    }
    for (final l in layouts) {
      final n = l.name.toLowerCase();
      if (n.startsWith(code)) return l.id;
      if (n.contains('($code')) return l.id;
      if (n.contains(' $code ')) return l.id;
    }
    return layouts.first.id;
  }

  Future<void> setKeyboardLayoutByCode(String codeOrId) async {
    final id = await resolveKeyboardLayoutId(codeOrId);
    await setKeyboardLayout(id);
  }

  Future<void> activateProfile(GadgetProfile profile) async {
    await _methods.invokeMethod<void>('activateProfile', profile.toMap());
  }

  Future<void> deactivate() async {
    await _methods.invokeMethod<void>('deactivate');
  }

  Future<bool> panicStop({String? executionId}) async {
    return await _methods.invokeMethod<bool>('panicStop', {
          if (executionId != null) 'executionId': executionId,
        }) ??
        false;
  }

  Future<void> retryOpenHidWriters() async {
    await _methods.invokeMethod<void>('retryOpenHidWriters');
  }

  Future<void> cancelExecution(String executionId) async {
    final id = executionId.trim();
    final primary = id.isEmpty ? '*' : id;
    await _methods.invokeMethod<void>('cancelExecution', {
      'executionId': primary,
    });
    if (primary != '*') {
      await _methods.invokeMethod<void>('cancelExecution', {
        'executionId': '*',
      });
    }
  }

  Future<bool> confirmButtonPrompt(String executionId, String promptId) async {
    return await _methods.invokeMethod<bool>('confirmButtonPrompt', {
          'executionId': executionId,
          'promptId': promptId,
        }) ??
        false;
  }

  Future<bool> pressScriptButton(String executionId) async {
    return await _methods.invokeMethod<bool>('pressScriptButton', {
          'executionId': executionId,
        }) ??
        false;
  }

  Future<void> executeDuckyScript({
    required String script,
    required double delayMultiplier,
    String? executionId,
  }) async {
    await _methods.invokeMethod<void>('executeDuckyScript', {
      'script': script,
      'delayMultiplier': delayMultiplier,
      'executionId': executionId,
    });
  }

  Future<ValidationIssue?> validateDuckyScript(String script) async {
    final diagnostic = await _methods.invokeMapMethod<String, dynamic>(
      'validateDuckyScript',
      {'script': script},
    );
    if (diagnostic == null) return null;
    return ValidationIssue(
      line: (diagnostic['line'] as num?)?.toInt() ?? 0,
      severity: IssueSeverity.error,
      message: diagnostic['message'] as String? ?? 'Invalid script',
    );
  }

  Future<int> estimateDuckyScriptDurationMs({
    required String script,
    required double delayMultiplier,
    int? keyboardLayoutId,
  }) async {
    final v = await _methods.invokeMethod<dynamic>(
      'estimateDuckyScriptDuration',
      {
        'script': script,
        'delayMultiplier': delayMultiplier,
        if (keyboardLayoutId != null) 'keyboardLayoutId': keyboardLayoutId,
      },
    );
    if (v is num) return v.toInt();
    return int.tryParse(v?.toString() ?? '') ?? 0;
  }

  Future<void> testMouseMove({
    int dx = 8,
    int dy = 0,
    int wheel = 0,
    int buttons = 0,
  }) async {
    await _methods.invokeMethod<void>('testMouseMove', {
      'dx': dx,
      'dy': dy,
      'wheel': wheel,
      'buttons': buttons,
    });
  }

  Future<void> testKeyboardKey(String label) async {
    await _methods.invokeMethod<void>('testKeyboardKey', {'label': label});
  }

  Future<void> testCtrlAltDel() async {
    await _methods.invokeMethod<void>('testCtrlAltDel');
  }

  Future<void> setHidGraceWindowMs(int ms) async {
    await _methods.invokeMethod<void>('setHidGraceWindowMs', {'ms': ms});
  }

  Future<void> setTypingSpeedFactor(double factor) async {
    await _methods.invokeMethod<void>('setTypingSpeedFactor', factor);
  }

  Future<void> setUnicodeFallbackMode(String mode) async {
    await _methods.invokeMethod<void>('setUnicodeFallbackMode', {'mode': mode});
  }

  Future<void> setRiskyFastMode(bool enabled) async {
    await _methods.invokeMethod<void>('setRiskyFastMode', {'enabled': enabled});
  }

  Future<void> setDialShortcutConfig({
    required bool enabled,
    required String mode,
    String? script,
    String? name,
  }) async {
    await _methods.invokeMethod<void>('setDialShortcutConfig', {
      'enabled': enabled,
      'mode': mode,
      'script': script,
      'name': name,
    });
  }

  Future<void> setDialShortcutBindings({
    required List<DialShortcutBinding> bindings,
  }) async {
    await _methods.invokeMethod<void>('setDialShortcutBindings', {
      'bindings': bindings
          .map(
            (b) => {
              'code': b.code,
              'enabled': b.enabled,
              'mode': b.mode,
              'payloadId': b.payloadId,
              'script': b.script,
              'name': b.name,
            },
          )
          .toList(),
    });
  }

  static Map<String, dynamic> _asMap(dynamic event) {
    if (event is Map) {
      final out = <String, dynamic>{};
      event.forEach((k, v) {
        out[k.toString()] = v;
      });
      return out;
    }
    return <String, dynamic>{'value': event};
  }
}
