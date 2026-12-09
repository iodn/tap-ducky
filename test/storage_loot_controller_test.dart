import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tap_ducky/data/models/storage_image_size.dart';
import 'package:tap_ducky/data/services/storage_loot_service.dart';
import 'package:tap_ducky/state/controllers/storage_loot_controller.dart';
import 'package:tap_ducky/state/providers.dart';

class _RecordingService extends StorageLootService {
  _RecordingService({this.clearResult = false, this.resetResult = true});

  final bool clearResult;
  final bool resetResult;
  int overviewCalls = 0;
  final List<int> requestedSizes = <int>[];
  int resets = 0;

  @override
  Future<StorageOverview> getStorageOverview({int limit = 2000}) async {
    overviewCalls++;
    return const StorageOverview.empty();
  }

  @override
  Future<LootOverview> getLootOverview({int previewLimit = 4096}) async =>
      LootOverview.empty();

  @override
  Future<bool> setStorageImageSize(int sizeBytes) async {
    requestedSizes.add(sizeBytes);
    return true;
  }

  @override
  Future<bool> resetStorageImage() async {
    resets++;
    return resetResult;
  }

  @override
  Future<bool> clearLoot() async => clearResult;
}

ProviderContainer _containerFor(_RecordingService service) =>
    ProviderContainer.test(
      overrides: [storageLootServiceProvider.overrideWithValue(service)],
    );

void main() {
  test('setImageSize saves the size and refreshes the snapshot', () async {
    final service = _RecordingService();
    final container = _containerFor(service);
    addTearDown(container.dispose);
    await container.read(storageLootControllerProvider.future);
    final before = service.overviewCalls;

    final saved = await container
        .read(storageLootControllerProvider.notifier)
        .setImageSize(256 * storageImageMebibyte);

    expect(saved, isTrue);
    expect(service.requestedSizes, <int>[256 * storageImageMebibyte]);
    expect(service.overviewCalls, greaterThan(before));
  });

  test('a failed clear still refreshes the snapshot', () async {
    final service = _RecordingService(clearResult: false);
    final container = _containerFor(service);
    addTearDown(container.dispose);
    await container.read(storageLootControllerProvider.future);
    final before = service.overviewCalls;

    final cleared =
        await container.read(storageLootControllerProvider.notifier).clearLoot();

    expect(cleared, isFalse);
    expect(service.overviewCalls, greaterThan(before));
  });

  test('a failed reset still refreshes the snapshot', () async {
    final service = _RecordingService(resetResult: false);
    final container = _containerFor(service);
    addTearDown(container.dispose);
    await container.read(storageLootControllerProvider.future);
    final before = service.overviewCalls;

    final reset =
        await container.read(storageLootControllerProvider.notifier).resetStorageImage();

    expect(reset, isFalse);
    expect(service.overviewCalls, greaterThan(before));
  });

  test('reset formats the image and refreshes the snapshot', () async {
    final service = _RecordingService();
    final container = _containerFor(service);
    addTearDown(container.dispose);
    await container.read(storageLootControllerProvider.future);
    final before = service.overviewCalls;

    final reset =
        await container.read(storageLootControllerProvider.notifier).resetStorageImage();

    expect(reset, isTrue);
    expect(service.resets, 1);
    expect(service.overviewCalls, greaterThan(before));
  });
}
