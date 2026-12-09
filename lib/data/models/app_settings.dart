import 'dart:convert';

import 'package:material_ui/material_ui.dart';

import 'host_os.dart';

const Object _manualHostOsUnchanged = Object();

class AppSettings {
  const AppSettings({
    required this.themeMode,
    required this.enableLogging,
    required this.simulateRootAvailable,
    required this.simulateHidSupported,
    required this.delayMultiplier,
    required this.randomizeTiming,
    required this.keepScreenOn,
    required this.hiddenExecution,
    required this.showPowerUserHints,
    required this.lastProfileType,
    required this.hidGraceWindowMs,
    required this.unicodeFallbackMode,
    required this.riskyFastMode,
    required this.typingSpeedFactor,
    required this.typingSpeedSemanticsVersion,
    required this.dialShortcuts,
    required this.manualHostOs,
    this.bleAdvertisedName = defaultBleAdvertisedName,
    this.notificationTriggerEnabled = false,
    this.notificationTriggerUsbCode = defaultNotificationTriggerUsbCode,
    this.notificationTriggerBleCode = defaultNotificationTriggerBleCode,
  });

  final ThemeMode themeMode;
  final bool enableLogging;
  final bool simulateRootAvailable;
  final bool simulateHidSupported;
  final double delayMultiplier;
  final bool randomizeTiming;
  final bool keepScreenOn;
  final bool hiddenExecution;
  final bool showPowerUserHints;
  final String lastProfileType;
  final int hidGraceWindowMs;
  final String unicodeFallbackMode;
  final bool riskyFastMode;
  final double typingSpeedFactor;
  final int typingSpeedSemanticsVersion;
  final List<DialShortcutBinding> dialShortcuts;
  final HostOs? manualHostOs;
  final String bleAdvertisedName;
  final bool notificationTriggerEnabled;
  final String notificationTriggerUsbCode;
  final String notificationTriggerBleCode;

  static const String defaultBleAdvertisedName = 'TapDucky';
  static const String defaultNotificationTriggerUsbCode = 'TDEU';
  static const String defaultNotificationTriggerBleCode = 'TDEB';

  /// A trigger code is a single token so a notification can be matched as
  /// "<code> <payload name>". Empty input restores the fallback.
  static String normalizeNotificationTriggerCode(String raw, String fallback) {
    final token = raw.trim().split(RegExp(r'\s+')).first;
    if (token.isEmpty) return fallback;
    return token.length <= 24 ? token : token.substring(0, 24);
  }

  /// Trim, collapse whitespace, and cap the name by UTF-8 bytes so it fits
  /// the BLE scan response. Empty input restores the default.
  static String normalizeBleAdvertisedName(String raw) {
    final collapsed = raw.trim().replaceAll(RegExp(r'\s+'), ' ');
    if (collapsed.isEmpty) return defaultBleAdvertisedName;
    final out = StringBuffer();
    var bytes = 0;
    for (final rune in collapsed.runes) {
      final char = String.fromCharCode(rune);
      final size = utf8.encode(char).length;
      if (bytes + size > 24) break;
      out.write(char);
      bytes += size;
    }
    final normalized = out.toString();
    return normalized.isEmpty ? defaultBleAdvertisedName : normalized;
  }

  AppSettings copyWith({
    ThemeMode? themeMode,
    bool? enableLogging,
    bool? simulateRootAvailable,
    bool? simulateHidSupported,
    double? delayMultiplier,
    bool? randomizeTiming,
    bool? keepScreenOn,
    bool? hiddenExecution,
    bool? showPowerUserHints,
    String? lastProfileType,
    int? hidGraceWindowMs,
    String? unicodeFallbackMode,
    bool? riskyFastMode,
    double? typingSpeedFactor,
    int? typingSpeedSemanticsVersion,
    List<DialShortcutBinding>? dialShortcuts,
    Object? manualHostOs = _manualHostOsUnchanged,
    String? bleAdvertisedName,
    bool? notificationTriggerEnabled,
    String? notificationTriggerUsbCode,
    String? notificationTriggerBleCode,
  }) {
    return AppSettings(
      themeMode: themeMode ?? this.themeMode,
      enableLogging: enableLogging ?? this.enableLogging,
      simulateRootAvailable:
          simulateRootAvailable ?? this.simulateRootAvailable,
      simulateHidSupported: simulateHidSupported ?? this.simulateHidSupported,
      delayMultiplier: delayMultiplier ?? this.delayMultiplier,
      randomizeTiming: randomizeTiming ?? this.randomizeTiming,
      keepScreenOn: keepScreenOn ?? this.keepScreenOn,
      hiddenExecution: hiddenExecution ?? this.hiddenExecution,
      showPowerUserHints: showPowerUserHints ?? this.showPowerUserHints,
      lastProfileType: lastProfileType ?? this.lastProfileType,
      hidGraceWindowMs: hidGraceWindowMs ?? this.hidGraceWindowMs,
      unicodeFallbackMode: unicodeFallbackMode ?? this.unicodeFallbackMode,
      riskyFastMode: riskyFastMode ?? this.riskyFastMode,
      typingSpeedFactor: typingSpeedFactor ?? this.typingSpeedFactor,
      typingSpeedSemanticsVersion:
          typingSpeedSemanticsVersion ?? this.typingSpeedSemanticsVersion,
      dialShortcuts: dialShortcuts ?? this.dialShortcuts,
      manualHostOs: identical(manualHostOs, _manualHostOsUnchanged)
          ? this.manualHostOs
          : manualHostOs as HostOs?,
      bleAdvertisedName: bleAdvertisedName ?? this.bleAdvertisedName,
      notificationTriggerEnabled:
          notificationTriggerEnabled ?? this.notificationTriggerEnabled,
      notificationTriggerUsbCode:
          notificationTriggerUsbCode ?? this.notificationTriggerUsbCode,
      notificationTriggerBleCode:
          notificationTriggerBleCode ?? this.notificationTriggerBleCode,
    );
  }

  Map<String, dynamic> toJson() => {
    'themeMode': themeMode.name,
    'enableLogging': enableLogging,
    'simulateRootAvailable': simulateRootAvailable,
    'simulateHidSupported': simulateHidSupported,
    'delayMultiplier': delayMultiplier,
    'randomizeTiming': randomizeTiming,
    'keepScreenOn': keepScreenOn,
    'hiddenExecution': hiddenExecution,
    'showPowerUserHints': showPowerUserHints,
    'lastProfileType': lastProfileType,
    'hidGraceWindowMs': hidGraceWindowMs,
    'unicodeFallbackMode': unicodeFallbackMode,
    'riskyFastMode': riskyFastMode,
    'typingSpeedFactor': typingSpeedFactor,
    'typingSpeedSemanticsVersion': typingSpeedSemanticsVersion,
    'dialShortcuts': dialShortcuts.map((e) => e.toJson()).toList(),
    'manualHostOs': manualHostOs?.name,
    'bleAdvertisedName': bleAdvertisedName,
    'notificationTriggerEnabled': notificationTriggerEnabled,
    'notificationTriggerUsbCode': notificationTriggerUsbCode,
    'notificationTriggerBleCode': notificationTriggerBleCode,
  };

  static AppSettings defaults() => const AppSettings(
    themeMode: ThemeMode.system,
    enableLogging: true,
    simulateRootAvailable: true,
    simulateHidSupported: true,
    delayMultiplier: 1.0,
    randomizeTiming: true,
    keepScreenOn: false,
    hiddenExecution: true,
    showPowerUserHints: true,
    lastProfileType: 'composite',
    hidGraceWindowMs: 1500,
    unicodeFallbackMode: 'warn',
    riskyFastMode: false,
    typingSpeedFactor: 1.0,
    typingSpeedSemanticsVersion: 2,
    dialShortcuts: const <DialShortcutBinding>[
      DialShortcutBinding(
        code: '38250',
        enabled: false,
        mode: 'last',
        payloadId: null,
        script: null,
        name: null,
      ),
      DialShortcutBinding(
        code: '38251',
        enabled: false,
        mode: 'last',
        payloadId: null,
        script: null,
        name: null,
      ),
      DialShortcutBinding(
        code: '38252',
        enabled: false,
        mode: 'last',
        payloadId: null,
        script: null,
        name: null,
      ),
      DialShortcutBinding(
        code: '38253',
        enabled: false,
        mode: 'last',
        payloadId: null,
        script: null,
        name: null,
      ),
    ],
    manualHostOs: null,
    bleAdvertisedName: defaultBleAdvertisedName,
    notificationTriggerEnabled: false,
    notificationTriggerUsbCode: defaultNotificationTriggerUsbCode,
    notificationTriggerBleCode: defaultNotificationTriggerBleCode,
  );

  static AppSettings fromJson(Map<String, dynamic> json) {
    final theme = (json['themeMode'] ?? 'system').toString();
    var typingFactor = (json['typingSpeedFactor'] is num)
        ? (json['typingSpeedFactor'] as num).toDouble()
        : 1.0;
    var typingSemantics = (json['typingSpeedSemanticsVersion'] is num)
        ? (json['typingSpeedSemanticsVersion'] as num).toInt()
        : 0;
    if (typingSemantics < 2) {
      if (!typingFactor.isFinite || typingFactor <= 0) {
        typingFactor = 1.0;
      } else {
        typingFactor = 1.0 / typingFactor;
      }
      typingSemantics = 2;
    }
    final shortcutsRaw = json['dialShortcuts'];
    final parsedShortcuts = shortcutsRaw is List
        ? shortcutsRaw
              .whereType<Map>()
              .map(
                (e) => DialShortcutBinding.fromJson(e.cast<String, dynamic>()),
              )
              .toList()
        : <DialShortcutBinding>[];

    final legacyEnabled = (json['dialShortcutEnabled'] ?? false) == true;
    final legacyMode = (json['dialShortcutMode'] ?? 'last').toString();
    final legacyPayloadIdRaw = (json['dialShortcutPayloadId'] ?? '').toString();
    final legacyPayloadId = legacyPayloadIdRaw.isEmpty
        ? null
        : legacyPayloadIdRaw;

    final manualHostOsRaw = json['manualHostOs']?.toString();
    final manualHostOs = HostOs.fromName(manualHostOsRaw);

    final normalized = parsedShortcuts.map((b) {
      if (b.code == '78259') return b.copyWith(code: '38250');
      if (b.code == '78260') return b.copyWith(code: '38251');
      if (b.code == '78261') return b.copyWith(code: '38252');
      if (b.code == '78262') return b.copyWith(code: '38253');
      return b;
    }).toList();

    final mergedShortcuts = normalized.isNotEmpty
        ? normalized
        : <DialShortcutBinding>[
            DialShortcutBinding(
              code: '38250',
              enabled: legacyEnabled,
              mode: legacyMode,
              payloadId: legacyPayloadId,
              script: null,
              name: null,
            ),
          ];

    return AppSettings(
      themeMode: ThemeMode.values.firstWhere(
        (e) => e.name == theme,
        orElse: () => ThemeMode.system,
      ),
      enableLogging: (json['enableLogging'] ?? true) == true,
      simulateRootAvailable: (json['simulateRootAvailable'] ?? true) == true,
      simulateHidSupported: (json['simulateHidSupported'] ?? true) == true,
      delayMultiplier: (json['delayMultiplier'] is num)
          ? (json['delayMultiplier'] as num).toDouble()
          : 1.0,
      randomizeTiming: (json['randomizeTiming'] ?? true) == true,
      keepScreenOn: (json['keepScreenOn'] ?? false) == true,
      hiddenExecution: (json['hiddenExecution'] ?? true) == true,
      showPowerUserHints: (json['showPowerUserHints'] ?? true) == true,
      lastProfileType: (json['lastProfileType'] ?? 'composite').toString(),
      hidGraceWindowMs: (json['hidGraceWindowMs'] is num)
          ? (json['hidGraceWindowMs'] as num).toInt()
          : 1500,
      unicodeFallbackMode: switch (json['unicodeFallbackMode']
          ?.toString()
          .trim()
          .toLowerCase()) {
        'skip' => 'skip',
        'ascii' => 'ascii',
        _ => 'warn',
      },
      riskyFastMode: (json['riskyFastMode'] ?? false) == true,
      typingSpeedFactor: typingFactor,
      typingSpeedSemanticsVersion: typingSemantics,
      dialShortcuts: mergedShortcuts,
      manualHostOs: manualHostOs == HostOs.unknown ? null : manualHostOs,
      bleAdvertisedName: normalizeBleAdvertisedName(
        (json['bleAdvertisedName'] ?? defaultBleAdvertisedName).toString(),
      ),
      notificationTriggerEnabled:
          (json['notificationTriggerEnabled'] ?? false) == true,
      notificationTriggerUsbCode: normalizeNotificationTriggerCode(
        (json['notificationTriggerUsbCode'] ??
                defaultNotificationTriggerUsbCode)
            .toString(),
        defaultNotificationTriggerUsbCode,
      ),
      notificationTriggerBleCode: normalizeNotificationTriggerCode(
        (json['notificationTriggerBleCode'] ??
                defaultNotificationTriggerBleCode)
            .toString(),
        defaultNotificationTriggerBleCode,
      ),
    );
  }
}

class DialShortcutBinding {
  const DialShortcutBinding({
    required this.code,
    required this.enabled,
    required this.mode,
    required this.payloadId,
    required this.script,
    required this.name,
  });

  final String code;
  final bool enabled;
  final String mode;
  final String? payloadId;
  final String? script;
  final String? name;

  DialShortcutBinding copyWith({
    String? code,
    bool? enabled,
    String? mode,
    String? payloadId,
    String? script,
    String? name,
  }) {
    return DialShortcutBinding(
      code: code ?? this.code,
      enabled: enabled ?? this.enabled,
      mode: mode ?? this.mode,
      payloadId: payloadId ?? this.payloadId,
      script: script ?? this.script,
      name: name ?? this.name,
    );
  }

  Map<String, dynamic> toJson() => {
    'code': code,
    'enabled': enabled,
    'mode': mode,
    'payloadId': payloadId,
    'script': script,
    'name': name,
  };

  static DialShortcutBinding fromJson(Map<String, dynamic> json) {
    final code = (json['code'] ?? '').toString();
    final payloadIdRaw = (json['payloadId'] ?? '').toString();
    final payloadId = payloadIdRaw.isEmpty ? null : payloadIdRaw;
    final scriptRaw = (json['script'] ?? '').toString();
    final script = scriptRaw.isEmpty ? null : scriptRaw;
    final nameRaw = (json['name'] ?? '').toString();
    final name = nameRaw.isEmpty ? null : nameRaw;
    return DialShortcutBinding(
      code: code,
      enabled: (json['enabled'] ?? false) == true,
      mode: (json['mode'] ?? 'last').toString(),
      payloadId: payloadId,
      script: script,
      name: name,
    );
  }
}
