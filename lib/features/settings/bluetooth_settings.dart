import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

import '../../data/models/app_settings.dart';
import '../../state/controllers/app_settings_controller.dart';

class BluetoothSettings extends ConsumerWidget {
  const BluetoothSettings({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final async = ref.watch(appSettingsControllerProvider);
    final name = async.value?.bleAdvertisedName;
    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 24),
      children: [
        Card(
          child: ListTile(
            leading: const Icon(Icons.badge_outlined),
            title: const Text('Advertised name'),
            subtitle: Text(
              name ?? AppSettings.defaultBleAdvertisedName,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
            trailing: const Icon(Icons.chevron_right),
            onTap: name == null
                ? null
                : () => _editName(context, ref, name),
          ),
        ),
      ],
    );
  }

  Future<void> _editName(
    BuildContext context,
    WidgetRef ref,
    String current,
  ) async {
    final next = await showDialog<String>(
      context: context,
      builder: (_) => _AdvertisedNameDialog(initial: current),
    );
    if (next == null || !context.mounted) return;
    try {
      await ref
          .read(appSettingsControllerProvider.notifier)
          .setBleAdvertisedName(next);
    } catch (_) {
      if (!context.mounted) return;
      ScaffoldMessenger.of(context)
        ..hideCurrentSnackBar()
        ..showSnackBar(
          const SnackBar(content: Text('Could not save the Bluetooth name.')),
        );
    }
  }
}

class _AdvertisedNameDialog extends StatefulWidget {
  const _AdvertisedNameDialog({required this.initial});

  final String initial;

  @override
  State<_AdvertisedNameDialog> createState() => _AdvertisedNameDialogState();
}

class _AdvertisedNameDialogState extends State<_AdvertisedNameDialog> {
  late final TextEditingController _controller = TextEditingController(
    text: widget.initial,
  );

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Advertised name'),
      content: TextField(
        controller: _controller,
        autofocus: true,
        maxLength: 24,
        autocorrect: false,
        enableSuggestions: false,
        textInputAction: TextInputAction.done,
        textCapitalization: TextCapitalization.words,
        decoration: const InputDecoration(labelText: 'Name'),
        onSubmitted: (value) => Navigator.of(context).pop(value),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.of(context).pop(),
          child: const Text('Cancel'),
        ),
        FilledButton(
          onPressed: () => Navigator.of(context).pop(_controller.text),
          child: const Text('Save'),
        ),
      ],
    );
  }
}
