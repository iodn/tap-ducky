import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../data/models/advanced_settings.dart';
import '../providers.dart';

final advancedSettingsControllerProvider =
    AsyncNotifierProvider<AdvancedSettingsController, AdvancedSettings>(
      AdvancedSettingsController.new,
    );

class AdvancedSettingsController extends AsyncNotifier<AdvancedSettings> {
  Future<void> _layoutUpdates = Future.value();
  static const String _none = '—';
  static const List<String> _knownHotkeyActions = <String>[
    'stop_execution',
    'arm_toggle',
    'arm_toggle_usb',
    'arm_toggle_ble',
    'execute_recent',
    'execute_selected',
  ];

  @override
  Future<AdvancedSettings> build() async {
    final repo = await ref.watch(advancedSettingsRepositoryProvider.future);
    final loaded = repo.load();
    final sanitized = _sanitizeHotkeys(loaded);
    if (!_hotkeysEqual(loaded.hotkeys, sanitized.hotkeys)) {
      await repo.save(sanitized);
    }
    return sanitized;
  }

  Future<void> setKeyboardLayout(String layout) => _queueLayoutUpdate(() async {
    final current = state.value ?? AdvancedSettings.defaults();
    final option = current
        .copyWith(keyboardLayout: layout)
        .keyboardLayoutOption;
    if (option == null)
      throw ArgumentError.value(
        layout,
        'layout',
        'Unsupported keyboard layout',
      );
    await ref
        .read(platformGadgetServiceProvider)
        .setKeyboardLayout(option.backendId);
    await _save((state.value ?? current).copyWith(keyboardLayout: option.id));
  });

  Future<void> setDefaultVid(String vid) async {
    final current = state.value ?? AdvancedSettings.defaults();
    await _save(current.copyWith(defaultVid: vid));
  }

  Future<void> setDefaultPid(String pid) async {
    final current = state.value ?? AdvancedSettings.defaults();
    await _save(current.copyWith(defaultPid: pid));
  }

  Future<void> applyUsbIdentity({
    required String vid,
    required String pid,
    required String manufacturer,
    required String product,
  }) async {
    final current = state.value ?? AdvancedSettings.defaults();
    await _save(
      current.copyWith(
        defaultVid: vid,
        defaultPid: pid,
        defaultManufacturer: manufacturer,
        defaultProduct: product,
      ),
    );
  }

  Future<void> resetUsbIdentity() async {
    final defaults = AdvancedSettings.defaults();
    final current = state.value ?? defaults;
    await _save(
      current.copyWith(
        defaultVid: defaults.defaultVid,
        defaultPid: defaults.defaultPid,
        defaultManufacturer: '',
        defaultProduct: '',
      ),
    );
  }

  Future<void> setPreferredUdc(String udc) async {
    final current = state.value ?? AdvancedSettings.defaults();
    await _save(
      current.copyWith(
        preferredUdc: AdvancedSettings.normalizePreferredUdc(udc),
      ),
    );
  }

  Future<void> addCommandPreset(String preset) async {
    final current = state.value ?? AdvancedSettings.defaults();
    final next = [
      ...current.commandPresets,
      preset,
    ].where((s) => s.trim().isNotEmpty).toList();
    await _save(current.copyWith(commandPresets: next));
  }

  Future<void> updateCommandPreset(int index, String preset) async {
    final current = state.value ?? AdvancedSettings.defaults();
    if (index < 0 || index >= current.commandPresets.length) return;
    final next = [...current.commandPresets];
    next[index] = preset;
    await _save(
      current.copyWith(
        commandPresets: next.where((s) => s.trim().isNotEmpty).toList(),
      ),
    );
  }

  Future<void> removeCommandPreset(int index) async {
    final current = state.value ?? AdvancedSettings.defaults();
    if (index < 0 || index >= current.commandPresets.length) return;
    final next = [...current.commandPresets]..removeAt(index);
    await _save(current.copyWith(commandPresets: next));
  }

  Future<void> setHotkey(String action, String binding) async {
    final currentRaw = state.value ?? AdvancedSettings.defaults();
    final current = _sanitizeHotkeys(currentRaw);

    final normalized = _normalizeBinding(binding);
    if (normalized != _none) {
      for (final e in current.hotkeys.entries) {
        if (e.key == action) continue;
        if (_normalizeBinding(e.value) == normalized) {
          state = AsyncData(current);
          return;
        }
      }
    }

    final existing = _normalizeBinding(current.hotkeys[action] ?? _none);
    if (existing == normalized) {
      state = AsyncData(current);
      return;
    }

    final next = <String, String>{...current.hotkeys, action: normalized};
    await _save(_sanitizeHotkeys(current.copyWith(hotkeys: next)));
  }

  Future<void> setExecuteSelectedPayloadId(String payloadId) async {
    final current = state.value ?? AdvancedSettings.defaults();
    final id = payloadId.trim();
    if (current.executeSelectedPayloadId == id) return;
    await _save(current.copyWith(executeSelectedPayloadId: id));
  }

  Future<void> resetToDefaults() => _queueLayoutUpdate(() async {
    final defaults = AdvancedSettings.defaults();
    await ref
        .read(platformGadgetServiceProvider)
        .setKeyboardLayout(defaults.keyboardLayoutBackendId);
    await _save(defaults);
  });

  Future<void> _queueLayoutUpdate(Future<void> Function() update) {
    final pending = _layoutUpdates.then((_) => update());
    _layoutUpdates = pending.then<void>(
      (_) {},
      onError: (Object _, StackTrace _) {},
    );
    return pending;
  }

  Future<void> _save(AdvancedSettings s) async {
    state = AsyncData(s);
    final repo = await ref.read(advancedSettingsRepositoryProvider.future);
    await repo.save(s);
  }

  String _normalizeBinding(String raw) {
    final t = raw.trim();
    return t.isEmpty ? _none : t;
  }

  bool _hotkeysEqual(Map<String, String> a, Map<String, String> b) {
    if (identical(a, b)) return true;
    if (a.length != b.length) return false;
    for (final e in a.entries) {
      if (b[e.key] != e.value) return false;
    }
    return true;
  }

  AdvancedSettings _sanitizeHotkeys(AdvancedSettings s) {
    final base = <String, String>{
      ...AdvancedSettings.defaults().hotkeys,
      ...s.hotkeys,
    };

    final seen = <String>{};
    final out = <String, String>{...base};

    for (final action in _knownHotkeyActions) {
      final v = _normalizeBinding(base[action] ?? _none);
      if (v == _none) {
        out[action] = _none;
        continue;
      }
      if (seen.contains(v)) {
        out[action] = _none;
        continue;
      }
      seen.add(v);
      out[action] = v;
    }

    return s.copyWith(hotkeys: out);
  }
}
