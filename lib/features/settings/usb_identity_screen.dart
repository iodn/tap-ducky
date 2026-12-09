import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

import '../../data/db/usb_ids_db.dart';
import '../../data/models/advanced_settings.dart';
import '../../state/controllers/advanced_settings_controller.dart';

class UsbIdentityScreen extends ConsumerStatefulWidget {
  const UsbIdentityScreen({super.key});

  @override
  ConsumerState<UsbIdentityScreen> createState() => _UsbIdentityScreenState();
}

class _UsbIdentityScreenState extends ConsumerState<UsbIdentityScreen> {
  final _controller = TextEditingController();
  Timer? _debounce;
  String _query = '';
  Future<List<UsbProduct>>? _results;
  bool _applying = false;

  @override
  void dispose() {
    _debounce?.cancel();
    _controller.dispose();
    super.dispose();
  }

  void _search(String input) {
    _debounce?.cancel();
    final query = input.trim();
    setState(() {
      _query = query;
      _results = null;
    });
    if (query.length < 2) return;
    _debounce = Timer(const Duration(milliseconds: 250), () {
      if (!mounted) return;
      setState(() {
        _results = ref
            .read(usbIdsDbProvider.future)
            .then((db) => db.searchProducts(query));
      });
    });
  }

  static String _idPair(UsbProduct product) =>
      '${product.vidHex}:${product.pidHex}';

  Future<void> _apply(UsbProduct product) async {
    if (_applying) return;
    setState(() => _applying = true);
    try {
      await ref
          .read(advancedSettingsControllerProvider.notifier)
          .applyUsbIdentity(
            vid: product.vidHex,
            pid: product.pidHex,
            manufacturer: product.vendorName,
            product: product.productName,
          );
      if (!mounted) return;
      Navigator.of(context).pop(true);
    } catch (_) {
      if (!mounted) return;
      setState(() => _applying = false);
      ScaffoldMessenger.of(context)
        ..hideCurrentSnackBar()
        ..showSnackBar(
          const SnackBar(content: Text('Could not apply the identity.')),
        );
    }
  }

  Future<void> _reset() async {
    if (_applying) return;
    setState(() => _applying = true);
    try {
      await ref
          .read(advancedSettingsControllerProvider.notifier)
          .resetUsbIdentity();
      if (!mounted) return;
      Navigator.of(context).pop(true);
    } catch (_) {
      if (!mounted) return;
      setState(() => _applying = false);
      ScaffoldMessenger.of(context)
        ..hideCurrentSnackBar()
        ..showSnackBar(
          const SnackBar(content: Text('Could not reset the identity.')),
        );
    }
  }

  bool _isCurrent(String vid, String pid, AdvancedSettings settings) {
    return _sameHex(vid, settings.defaultVid) &&
        _sameHex(pid, settings.defaultPid);
  }

  bool _isDefault(AdvancedSettings settings) {
    final defaults = AdvancedSettings.defaults();
    return _sameHex(settings.defaultVid, defaults.defaultVid) &&
        _sameHex(settings.defaultPid, defaults.defaultPid);
  }

  Widget _currentTile(AdvancedSettings settings) {
    final product = settings.defaultProduct.trim();
    final manufacturer = settings.defaultManufacturer.trim();
    final subtitle = manufacturer.isEmpty
        ? '${settings.defaultVid}:${settings.defaultPid}'
        : '$manufacturer · ${settings.defaultVid}:${settings.defaultPid}';
    return ListTile(
      leading: Icon(
        Icons.check_circle,
        color: Theme.of(context).colorScheme.primary,
      ),
      title: Text(
        product.isEmpty ? 'Custom identity' : product,
        maxLines: 1,
        overflow: TextOverflow.ellipsis,
      ),
      subtitle: Text(subtitle, maxLines: 1, overflow: TextOverflow.ellipsis),
      onTap: () => Navigator.of(context).pop(),
    );
  }

  Widget _defaultTile(AdvancedSettings settings) {
    final defaults = AdvancedSettings.defaults();
    final selected = _isDefault(settings) && settings.defaultProduct.isEmpty;
    return ListTile(
      leading: const Icon(Icons.usb),
      title: const Text('TapDucky default'),
      subtitle: Text('${defaults.defaultVid}:${defaults.defaultPid}'),
      trailing: selected ? const Icon(Icons.check) : null,
      onTap: selected ? null : _reset,
    );
  }

  @override
  Widget build(BuildContext context) {
    final settings = ref.watch(advancedSettingsControllerProvider).value;
    final current = settings?.defaultProduct.trim() ?? '';
    final hasCustomIdentity =
        settings != null && (!_isDefault(settings) || current.isNotEmpty);

    return Scaffold(
      appBar: AppBar(
        leading: const CloseButton(),
        title: const Text('USB identity'),
        bottom: _applying
            ? const PreferredSize(
                preferredSize: Size.fromHeight(2),
                child: LinearProgressIndicator(minHeight: 2),
              )
            : null,
      ),
      body: SafeArea(
        top: false,
        child: Column(
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 8, 16, 12),
              child: TextField(
                controller: _controller,
                onChanged: _search,
                textInputAction: TextInputAction.search,
                decoration: InputDecoration(
                  labelText: 'Search products or VID:PID',
                  prefixIcon: const Icon(Icons.search),
                  suffixIcon: _controller.text.isEmpty
                      ? null
                      : IconButton(
                          tooltip: 'Clear search',
                          icon: const Icon(Icons.clear),
                          onPressed: () {
                            _controller.clear();
                            _search('');
                          },
                        ),
                ),
              ),
            ),
            Expanded(
              child: _query.length < 2
                  ? ListView(
                      children: [
                        if (settings != null && hasCustomIdentity)
                          _currentTile(settings),
                        if (settings != null) _defaultTile(settings),
                      ],
                    )
                  : FutureBuilder<List<UsbProduct>>(
                      future: _results,
                      builder: (context, snapshot) {
                        if (snapshot.connectionState != ConnectionState.done) {
                          return const Center(
                            child: CircularProgressIndicator(),
                          );
                        }
                        if (snapshot.hasError) {
                          return Center(
                            child: TextButton(
                              onPressed: () => _search(_query),
                              child: const Text('Search failed. Try again'),
                            ),
                          );
                        }
                        final products = snapshot.requireData;
                        if (products.isEmpty) {
                          return const Center(
                            child: Text('No matching products.'),
                          );
                        }
                        return ListView.separated(
                          keyboardDismissBehavior:
                              ScrollViewKeyboardDismissBehavior.onDrag,
                          itemCount: products.length,
                          separatorBuilder: (_, _) => const Divider(height: 1),
                          itemBuilder: (context, index) {
                            final product = products[index];
                            final selected =
                                settings != null &&
                                _isCurrent(
                                  product.vidHex,
                                  product.pidHex,
                                  settings,
                                );
                            return ListTile(
                              title: Text(
                                product.productName,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                              subtitle: Text(
                                '${product.vendorName} · ${_idPair(product)}',
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                              trailing: selected
                                  ? const Icon(Icons.check)
                                  : null,
                              onTap: () => _apply(product),
                            );
                          },
                        );
                      },
                    ),
            ),
          ],
        ),
      ),
    );
  }
}

bool _sameHex(String a, String b) => _hexValue(a) == _hexValue(b);

int _hexValue(String raw) {
  final s = raw.trim().toLowerCase();
  if (s.isEmpty) return -1;
  final value = s.startsWith('0x') ? s.substring(2) : s;
  return int.tryParse(value, radix: 16) ?? -1;
}
