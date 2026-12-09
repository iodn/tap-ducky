import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../data/services/storage_loot_service.dart';
import '../providers.dart';

class StorageLootSnapshot {
  const StorageLootSnapshot({required this.storage, required this.loot});

  final StorageOverview storage;
  final LootOverview loot;
}

final storageLootControllerProvider =
    AsyncNotifierProvider<StorageLootController, StorageLootSnapshot>(
  StorageLootController.new,
);

class StorageLootController extends AsyncNotifier<StorageLootSnapshot> {
  StorageLootService get _service => ref.read(storageLootServiceProvider);

  @override
  Future<StorageLootSnapshot> build() => _load();

  Future<StorageLootSnapshot> _load() async {
    final storage = await _service.getStorageOverview();
    final loot = await _service.getLootOverview();
    return StorageLootSnapshot(storage: storage, loot: loot);
  }

  Future<void> refresh({bool silent = false}) async {
    if (!silent) state = const AsyncLoading();
    final next = await AsyncValue.guard(_load);
    if (!ref.mounted) return;
    state = next;
  }

  Future<String?> exportStorageFile(String path) =>
      _service.exportStorageFile(path);

  Future<bool> resetStorageImage() async {
    final formatted = await _service.resetStorageImage();
    await refresh(silent: true);
    return formatted;
  }

  Future<bool> setImageSize(int sizeBytes) async {
    final saved = await _service.setStorageImageSize(sizeBytes);
    if (saved) await refresh(silent: true);
    return saved;
  }

  Future<String?> exportLoot() => _service.exportLoot();

  Future<bool> clearLoot() async {
    final cleared = await _service.clearLoot();
    await refresh(silent: true);
    return cleared;
  }
}
