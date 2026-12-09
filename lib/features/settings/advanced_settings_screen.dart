import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../data/models/advanced_settings.dart';
import '../../data/models/app_settings.dart';
import '../../data/models/payload.dart';
import '../../state/controllers/advanced_settings_controller.dart';
import '../../state/controllers/app_settings_controller.dart';
import '../../state/controllers/payloads_controller.dart';
import '../../state/providers.dart';
import '../../widgets/ducky_script_text.dart';
import '../../widgets/configuration_page.dart';
import '../../widgets/payload_picker.dart';
import '../../widgets/confirm_dialog.dart';
import '../../widgets/section_header.dart';

class AdvancedSettingsScreen extends ConsumerWidget {
  const AdvancedSettingsScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final async = ref.watch(advancedSettingsControllerProvider);

    return Scaffold(
      appBar: AppBar(
        title: const Text('Advanced settings'),
        actions: [
          IconButton(
            tooltip: 'Reset',
            onPressed: async.hasValue
                ? () async {
                    final ok = await showConfirmDialog(
                      context,
                      title: 'Reset advanced settings',
                      message: 'Reset keyboard layout, USB identity, presets, and hotkeys?',
                      confirmLabel: 'Reset',
                      dangerous: true,
                    );
                    if (!ok || !context.mounted) return;
                    await _applyAdvancedSetting(
                      context,
                      ref
                          .read(advancedSettingsControllerProvider.notifier)
                          .resetToDefaults,
                    );
                  }
                : null,
            icon: const Icon(Icons.restart_alt),
          ),
        ],
      ),
      body: async.when(
        loading: () => const Center(child: CircularProgressIndicator()),
        error: (e, st) =>
            Center(child: Text('Failed to load advanced settings: $e')),
        data: (s) => _Body(settings: s),
      ),
    );
  }
}

class _Body extends ConsumerStatefulWidget {
  const _Body({required this.settings});

  final AdvancedSettings settings;

  @override
  ConsumerState<_Body> createState() => _BodyState();
}

class _BodyState extends ConsumerState<_Body> with WidgetsBindingObserver {
  int _notificationAccessEpoch = 0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) {
      setState(() => _notificationAccessEpoch++);
    }
  }

  static const Map<String, String> _hotkeyTitles = <String, String>{
    'arm_toggle': 'Arm / Disarm session (last used)',
    'arm_toggle_usb': 'Arm / Disarm USB session',
    'arm_toggle_ble': 'Arm / Disarm Bluetooth session',
    'stop_execution': 'Stop execution',
    'execute_recent': 'Execute most recent',
    'execute_selected': 'Execute selected payload',
  };
  static const List<String> _dialCodes = <String>[
    '38250',
    '38251',
    '38252',
    '38253',
  ];

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final hotkeys = widget.settings.hotkeys;
    final appSettingsAsync = ref.watch(appSettingsControllerProvider);
    final payloads =
        ref.watch(payloadsControllerProvider).value ?? const <Payload>[];

    return ListView(
      padding: const EdgeInsets.only(bottom: 24),
      children: [
        const SectionHeader(title: 'Presets & shortcuts'),
        ExpansionTile(
          key: const PageStorageKey('advanced-command-presets'),
          leading: const Icon(Icons.terminal),
          title: const Text('Command presets'),
          children: [
            for (final (index, preset)
                in widget.settings.commandPresets.indexed)
              _PresetTile(index: index, preset: preset),
            ListTile(
              leading: const Icon(Icons.add),
              title: const Text('Add preset'),
              onTap: () => _addPresetDialog(context, ref),
            ),
          ],
        ),
        ExpansionTile(
          key: const PageStorageKey('advanced-dial-shortcuts'),
          leading: const Icon(Icons.dialpad),
          title: const Text('Dial shortcuts'),
          children: [
            appSettingsAsync.when(
              loading: () => const Padding(
                padding: EdgeInsets.all(16),
                child: Center(child: CircularProgressIndicator()),
              ),
              error: (e, st) =>
                  const ListTile(title: Text('Could not load dial shortcuts')),
              data: (settings) {
                final bindings = _normalizeDialShortcuts(
                  settings.dialShortcuts,
                );
                return Column(
                  children: [
                    for (final binding in bindings)
                      _DialShortcutTile(
                        binding: binding,
                        payloads: payloads,
                        onChanged: (next) =>
                            _updateDialShortcut(ref, bindings, next),
                      ),
                    Padding(
                      padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
                      child: Text(
                        'Dial *#*#CODE#*#* in the phone app.',
                        style: TextStyle(color: cs.onSurfaceVariant),
                      ),
                    ),
                  ],
                );
              },
            ),
          ],
        ),
        ExpansionTile(
          key: const PageStorageKey('advanced-hotkeys'),
          leading: const Icon(Icons.keyboard_outlined),
          title: const Text('Hotkeys'),
          children: [
            for (final action in _hotkeyTitles.entries) ...[
              _HotkeyTile(
                action: action.key,
                title: action.value,
                allHotkeys: hotkeys,
                actionTitles: _hotkeyTitles,
              ),
              if (action.key == 'execute_selected')
                _ExecuteSelectedPayloadBinding(
                  payloads: payloads,
                  payloadId: widget.settings.executeSelectedPayloadId,
                  onChanged: (payload) => ref
                      .read(advancedSettingsControllerProvider.notifier)
                      .setExecuteSelectedPayloadId(payload.id),
                ),
            ],
          ],
        ),
        ExpansionTile(
          key: const PageStorageKey('advanced-notification-triggers'),
          leading: const Icon(Icons.notifications_active_outlined),
          title: const Text('Notification triggers'),
          onExpansionChanged: (open) {
            if (open) {
              setState(() => _notificationAccessEpoch++);
            }
          },
          children: [
            appSettingsAsync.when(
              loading: () => const Padding(
                padding: EdgeInsets.all(16),
                child: Center(child: CircularProgressIndicator()),
              ),
              error: (e, st) => const ListTile(
                title: Text('Could not load notification trigger settings'),
              ),
              data: (settings) => Column(
                children: [
                  SwitchListTile(
                    title: const Text('Enable notification triggers'),
                    subtitle: const Text(
                      'Run a payload when a notification contains a trigger code',
                    ),
                    value: settings.notificationTriggerEnabled,
                    onChanged: (value) => ref
                        .read(appSettingsControllerProvider.notifier)
                        .setNotificationTriggerEnabled(value),
                  ),
                  ListTile(
                    leading: const Icon(Icons.usb),
                    title: const Text('USB trigger code'),
                    subtitle: Text(settings.notificationTriggerUsbCode),
                    trailing: const Icon(Icons.edit),
                    onTap: () => _editNotificationCode(ble: false),
                  ),
                  ListTile(
                    leading: const Icon(Icons.bluetooth),
                    title: const Text('Bluetooth trigger code'),
                    subtitle: Text(settings.notificationTriggerBleCode),
                    trailing: const Icon(Icons.edit),
                    onTap: () => _editNotificationCode(ble: true),
                  ),
                  FutureBuilder<bool>(
                    key: ValueKey(
                      'notification-access-$_notificationAccessEpoch',
                    ),
                    future: ref
                        .read(platformGadgetServiceProvider)
                        .isNotificationListenerEnabled(),
                    builder: (context, snapshot) {
                      final checking =
                          snapshot.connectionState == ConnectionState.waiting;
                      final allowed = snapshot.data ?? false;
                      return ListTile(
                        leading: const Icon(Icons.notifications_outlined),
                        title: const Text('Notification access'),
                        subtitle: Text(
                          checking
                              ? 'Checking…'
                              : (allowed
                                    ? 'Allowed'
                                    : 'Not allowed — tap to enable'),
                        ),
                        trailing: const Icon(Icons.open_in_new),
                        onTap: () async {
                          await ref
                              .read(platformGadgetServiceProvider)
                              .openNotificationListenerSettings();
                        },
                      );
                    },
                  ),
                  Padding(
                    padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
                    child: Text(
                      'Send "${settings.notificationTriggerUsbCode} <payload name>" '
                      'to arm USB and run that payload, or '
                      '"${settings.notificationTriggerBleCode} <payload name>" '
                      'to arm Bluetooth and run it. Notification access is required. '
                      'Any app that can post a notification can trigger a payload.',
                      style: TextStyle(
                        color: cs.onSurfaceVariant,
                        fontSize: 12,
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ],
        ),
      ],
    );
  }

  Future<void> _addPresetDialog(BuildContext context, WidgetRef ref) async {
    final res = await showConfigurationPage<String>(
      context,
      (_) => const TextConfigurationPage(
        title: 'New preset',
        fieldLabel: 'Command',
        highlightScript: true,
        actionLabel: 'Add',
        hint: 'STRING hello',
      ),
    );
    if (!context.mounted) return;
    if (res == null || res.trim().isEmpty) return;
    await ref
        .read(advancedSettingsControllerProvider.notifier)
        .addCommandPreset(res.trim());
  }

  Future<void> _editNotificationCode({required bool ble}) async {
    final settings = ref.read(appSettingsControllerProvider).value;
    if (settings == null) return;
    final current = ble
        ? settings.notificationTriggerBleCode
        : settings.notificationTriggerUsbCode;
    final res = await showConfigurationPage<String>(
      context,
      (_) => TextConfigurationPage(
        title: ble ? 'Bluetooth trigger code' : 'USB trigger code',
        fieldLabel: 'Code',
        actionLabel: 'Save',
        initialValue: current,
        hint: ble
            ? AppSettings.defaultNotificationTriggerBleCode
            : AppSettings.defaultNotificationTriggerUsbCode,
      ),
    );
    if (!mounted || res == null) return;
    final controller = ref.read(appSettingsControllerProvider.notifier);
    if (ble) {
      await controller.setNotificationTriggerBleCode(res);
    } else {
      await controller.setNotificationTriggerUsbCode(res);
    }
  }

  List<DialShortcutBinding> _normalizeDialShortcuts(
    List<DialShortcutBinding> existing,
  ) {
    final map = <String, DialShortcutBinding>{};
    for (final b in existing) {
      if (b.code.isEmpty) continue;
      map[b.code] = b;
    }
    final out = <DialShortcutBinding>[];
    for (final code in _dialCodes) {
      final existingBinding = map[code];
      out.add(
        existingBinding ??
            DialShortcutBinding(
              code: code,
              enabled: false,
              mode: 'last',
              payloadId: null,
              script: null,
              name: null,
            ),
      );
    }
    return out;
  }

  Future<void> _updateDialShortcut(
    WidgetRef ref,
    List<DialShortcutBinding> all,
    DialShortcutBinding updated,
  ) async {
    final next = <DialShortcutBinding>[];
    for (final b in all) {
      if (b.code == updated.code) {
        next.add(updated);
      } else {
        next.add(b);
      }
    }
    await ref
        .read(appSettingsControllerProvider.notifier)
        .setDialShortcuts(next);
  }
}

class _DialShortcutTile extends StatelessWidget {
  const _DialShortcutTile({
    required this.binding,
    required this.payloads,
    required this.onChanged,
  });

  final DialShortcutBinding binding;
  final List<Payload> payloads;
  final ValueChanged<DialShortcutBinding> onChanged;

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final mode = (binding.mode == 'payload') ? 'payload' : 'last';
    Payload? selectedPayload;
    if (mode == 'payload' && binding.payloadId != null) {
      for (final p in payloads) {
        if (p.id == binding.payloadId) {
          selectedPayload = p;
          break;
        }
      }
    }
    final subtitle = mode == 'payload'
        ? (selectedPayload?.name ?? 'Select a payload')
        : 'Last executed script';

    return ExpansionTile(
      tilePadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
      childrenPadding: const EdgeInsets.fromLTRB(16, 10, 16, 12),
      title: Text('*#*#${binding.code}#*#*'),
      subtitle: Tooltip(
        message: subtitle,
        excludeFromSemantics: true,
        child: Text(subtitle, maxLines: 2, overflow: TextOverflow.ellipsis),
      ),
      trailing: Switch(
        value: binding.enabled,
        onChanged: (v) => onChanged(binding.copyWith(enabled: v)),
      ),
      children: [
        DropdownButtonFormField<String>(
          initialValue: mode,
          isExpanded: true,
          decoration: const InputDecoration(
            labelText: 'Target',
            border: OutlineInputBorder(),
          ),
          items: const [
            DropdownMenuItem(value: 'last', child: Text('Last executed')),
            DropdownMenuItem(value: 'payload', child: Text('Selected payload')),
          ],
          onChanged: (value) {
            if (value == null) return;
            onChanged(
              binding.copyWith(
                mode: value,
                payloadId: value == 'payload' ? binding.payloadId : null,
                script: value == 'payload' ? binding.script : null,
                name: value == 'payload' ? binding.name : null,
              ),
            );
          },
        ),
        if (mode == 'payload') ...[
          const SizedBox(height: 12),
          PayloadPicker(
            payloads: payloads,
            selected: selectedPayload,
            onChanged: (payload) => onChanged(
              binding.copyWith(
                payloadId: payload.id,
                script: payload.script,
                name: payload.name,
              ),
            ),
          ),
          if (payloads.isEmpty)
            Padding(
              padding: const EdgeInsets.only(top: 6),
              child: Text(
                'No payloads available to bind.',
                style: TextStyle(fontSize: 12, color: cs.onSurfaceVariant),
              ),
            ),
        ],
      ],
    );
  }
}

class _ExecuteSelectedPayloadBinding extends StatelessWidget {
  const _ExecuteSelectedPayloadBinding({
    required this.payloads,
    required this.payloadId,
    required this.onChanged,
  });

  final List<Payload> payloads;
  final String payloadId;
  final ValueChanged<Payload> onChanged;

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    Payload? selected;
    if (payloadId.isNotEmpty) {
      for (final payload in payloads) {
        if (payload.id == payloadId) {
          selected = payload;
          break;
        }
      }
    }

    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            'Payload executed by this hotkey',
            style: Theme.of(context).textTheme.labelMedium
                ?.copyWith(color: cs.onSurfaceVariant),
          ),
          const SizedBox(height: 6),
          PayloadPicker(
            payloads: payloads,
            selected: selected,
            onChanged: onChanged,
          ),
          if (payloadId.isNotEmpty && selected == null)
            Padding(
              padding: const EdgeInsets.only(top: 6),
              child: Text(
                'The assigned payload no longer exists. Choose another.',
                style: TextStyle(fontSize: 12, color: cs.error),
              ),
            ),
          if (payloads.isEmpty)
            Padding(
              padding: const EdgeInsets.only(top: 6),
              child: Text(
                'No payloads available to bind.',
                style: TextStyle(fontSize: 12, color: cs.onSurfaceVariant),
              ),
            ),
        ],
      ),
    );
  }
}

class _PresetTile extends ConsumerWidget {
  const _PresetTile({required this.index, required this.preset});

  final int index;
  final String preset;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return ListTile(
      leading: const Icon(Icons.code),
      title: Text('Preset ${index + 1}'),
      subtitle: DuckyScriptText(preset, maxLines: 2, fontSize: 12),
      trailing: PopupMenuButton<String>(
        onSelected: (v) async {
          switch (v) {
            case 'edit':
              await _edit(context, ref);
              return;
            case 'delete':
              final ok = await showConfirmDialog(
                context,
                title: 'Delete preset',
                message: 'Delete preset ${index + 1}?',
                confirmLabel: 'Delete',
                dangerous: true,
              );
              if (!ok) return;
              await ref
                  .read(advancedSettingsControllerProvider.notifier)
                  .removeCommandPreset(index);
              return;
          }
        },
        itemBuilder: (context) => const [
          PopupMenuItem(value: 'edit', child: Text('Edit')),
          PopupMenuItem(value: 'delete', child: Text('Delete')),
        ],
      ),
      onTap: () => _edit(context, ref),
    );
  }

  Future<void> _edit(BuildContext context, WidgetRef ref) async {
    final res = await showConfigurationPage<String>(
      context,
      (_) => TextConfigurationPage(
        title: 'Edit preset ${index + 1}',
        fieldLabel: 'Command',
        highlightScript: true,
        actionLabel: 'Save',
        initialValue: preset,
      ),
    );
    if (!context.mounted) return;
    if (res == null) return;
    await ref
        .read(advancedSettingsControllerProvider.notifier)
        .updateCommandPreset(index, res);
  }
}

class _HotkeyOption {
  const _HotkeyOption(this.value, this.title, this.subtitle);
  final String value;
  final String title;
  final String subtitle;
}

class _HotkeyTile extends ConsumerWidget {
  const _HotkeyTile({
    required this.action,
    required this.title,
    required this.allHotkeys,
    required this.actionTitles,
  });

  final String action;
  final String title;
  final Map<String, String> allHotkeys;
  final Map<String, String> actionTitles;

  static const String _none = '—';

  List<_HotkeyOption> _options() {
    return const [
      _HotkeyOption('—', 'None', 'Disable this hotkey'),
      _HotkeyOption('Volume Up (double-tap)', 'Volume Up', 'Double-tap'),
      _HotkeyOption('Volume Up (triple-tap)', 'Volume Up', 'Triple-tap'),
      _HotkeyOption('Volume Up (long-press)', 'Volume Up', 'Long-press'),
      _HotkeyOption('Volume Down (double-tap)', 'Volume Down', 'Double-tap'),
      _HotkeyOption('Volume Down (triple-tap)', 'Volume Down', 'Triple-tap'),
      _HotkeyOption('Volume Down (long-press)', 'Volume Down', 'Long-press'),
    ];
  }

  String _norm(String s) {
    final t = s.trim();
    return t.isEmpty ? _none : t;
  }

  String? _usedByOtherAction(String candidate) {
    final c = _norm(candidate);
    if (c == _none) return null;
    for (final e in allHotkeys.entries) {
      if (e.key == action) continue;
      if (_norm(e.value) == c) return e.key;
    }
    return null;
  }

  Future<String?> _pickBinding(BuildContext context, String current) {
    final opts = _options();
    final groupValue = _norm(current);

    return showModalBottomSheet<String>(
      context: context,
      builder: (context) {
        final cs = Theme.of(context).colorScheme;
        return SafeArea(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              const SizedBox(height: 12),
              Container(
                width: 44,
                height: 4,
                decoration: BoxDecoration(
                  color: cs.onSurfaceVariant.withOpacity(0.35),
                  borderRadius: BorderRadius.circular(999),
                ),
              ),
              const SizedBox(height: 8),
              ListTile(
                title: Text(title),
                subtitle: Text(
                  'Select a gesture',
                  style: TextStyle(color: cs.onSurfaceVariant),
                ),
              ),
              Flexible(
                child: ListView.separated(
                  shrinkWrap: true,
                  itemCount: opts.length,
                  separatorBuilder: (_, __) => const Divider(height: 1),
                  itemBuilder: (context, i) {
                    final o = opts[i];
                    final selected = o.value == groupValue;
                    final usedBy = _usedByOtherAction(o.value);
                    final disabled =
                        usedBy != null && !selected && o.value != _none;
                    final extra = usedBy == null
                        ? ''
                        : ' (Assigned to ${actionTitles[usedBy] ?? usedBy})';

                    return ListTile(
                      enabled: !disabled,
                      leading: Radio<String>(
                        value: o.value,
                        groupValue: groupValue,
                        onChanged: disabled
                            ? null
                            : (v) => Navigator.of(context).pop(v),
                      ),
                      title: Text(o.title),
                      subtitle: Text('${o.subtitle}$extra'),
                      trailing: selected
                          ? const Icon(Icons.check)
                          : (disabled
                                ? Icon(Icons.lock, color: cs.onSurfaceVariant)
                                : null),
                      onTap: disabled
                          ? null
                          : () => Navigator.of(context).pop(o.value),
                    );
                  },
                ),
              ),
              const SizedBox(height: 8),
            ],
          ),
        );
      },
    );
  }

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final binding = allHotkeys[action] ?? _none;
    return ListTile(
      leading: const Icon(Icons.keyboard),
      title: Text(title),
      subtitle: Text(binding.trim().isEmpty ? _none : binding),
      trailing: const Icon(Icons.edit),
      onTap: () async {
        final picked = await _pickBinding(context, binding);
        if (picked == null) return;

        final normalized = _norm(picked);
        await ref
            .read(advancedSettingsControllerProvider.notifier)
            .setHotkey(action, normalized);

        final after = ref.read(advancedSettingsControllerProvider).value;
        final stored = _norm(after?.hotkeys[action] ?? _none);

        if (stored != normalized && context.mounted) {
          ScaffoldMessenger.of(context).showSnackBar(
            const SnackBar(
              content: Text(
                'This gesture is already assigned to another action.',
              ),
              duration: Duration(seconds: 2),
            ),
          );
        }
      },
    );
  }
}

Future<void> _applyAdvancedSetting(
  BuildContext context,
  Future<void> Function() update,
) async {
  try {
    await update();
  } catch (_) {
    if (context.mounted) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('Could not apply the change. Try again.')),
      );
    }
  }
}
