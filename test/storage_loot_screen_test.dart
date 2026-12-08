import 'dart:typed_data';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:tap_ducky/data/models/storage_image_size.dart';
import 'package:tap_ducky/data/services/storage_loot_service.dart';
import 'package:tap_ducky/features/storage/storage_loot_screen.dart';
import 'package:tap_ducky/state/providers.dart';

class _FakeStorageLootService extends StorageLootService {
  _FakeStorageLootService({required this.storage, required this.loot});

  final StorageOverview storage;
  final LootOverview loot;

  @override
  Future<StorageOverview> getStorageOverview({int limit = 2000}) async =>
      storage;

  @override
  Future<LootOverview> getLootOverview({int previewLimit = 4096}) async => loot;

  @override
  Future<bool> resetStorageImage() async => true;

  @override
  Future<bool> clearLoot() async => true;
}

StorageOverview _storageWithFile({
  int configuredSizeBytes = defaultStorageImageSizeBytes,
  bool attached = false,
}) =>
    StorageOverview(
      exists: true,
      attached: attached,
      executionActive: false,
      readable: true,
      path: '/data/files/storage.img',
      totalBytes: 64 * 1024 * 1024,
      usedBytes: 2048,
      freeBytes: 64 * 1024 * 1024 - 2048,
      fileCount: 1,
      directoryCount: 0,
      truncated: false,
      entries: const <StorageEntry>[
        StorageEntry(
          name: 'HELLO.TXT',
          path: 'HELLO.TXT',
          sizeBytes: 5,
          directory: false,
        ),
      ],
      configuredSizeBytes: configuredSizeBytes,
    );

StorageOverview _unreadableStorage() => const StorageOverview(
      exists: true,
      attached: false,
      executionActive: false,
      readable: false,
      path: '/data/files/storage.img',
      totalBytes: 0,
      usedBytes: 0,
      freeBytes: 0,
      fileCount: 0,
      directoryCount: 0,
      truncated: false,
      entries: <StorageEntry>[],
    );

LootOverview _lootWithBytes({bool reflectionActive = false}) => LootOverview(
      exists: true,
      path: '/data/files/loot.bin',
      sizeBytes: 2,
      modified: DateTime(2026, 12, 8, 13, 42),
      preview: Uint8List.fromList(<int>[0x41, 0x42]),
      previewTruncated: false,
      reflectionActive: reflectionActive,
    );

Future<void> _pumpScreen(
  WidgetTester tester,
  StorageLootService service,
) async {
  await tester.pumpWidget(
    ProviderScope(
      overrides: [storageLootServiceProvider.overrideWithValue(service)],
      child: const MaterialApp(home: StorageLootScreen()),
    ),
  );
  await tester.pumpAndSettle();
}

void main() {
  testWidgets('shows the storage image, host files and loot preview', (
    tester,
  ) async {
    await _pumpScreen(
      tester,
      _FakeStorageLootService(
        storage: _storageWithFile(),
        loot: _lootWithBytes(),
      ),
    );

    expect(find.text('USB storage image'), findsOneWidget);
    expect(find.text('HELLO.TXT'), findsOneWidget);
    expect(find.text('Loot'), findsOneWidget);
    expect(find.text('loot.bin'), findsOneWidget);
    expect(find.text('Hex'), findsOneWidget);
    expect(find.text('Format image'), findsOneWidget);
    expect(find.text('Share'), findsOneWidget);
    expect(find.text('Clear'), findsOneWidget);

    await tester.tap(find.text('ASCII'));
    await tester.pumpAndSettle();
    expect(find.textContaining('AB'), findsWidgets);
  });

  testWidgets('offers to create an image when none exists', (tester) async {
    await _pumpScreen(
      tester,
      _FakeStorageLootService(
        storage: const StorageOverview.empty(),
        loot: LootOverview.empty(),
      ),
    );

    expect(find.text('Create image'), findsOneWidget);
    expect(find.text('No image yet.'), findsOneWidget);
    expect(find.text('No loot yet'), findsOneWidget);
    expect(find.text('Format image'), findsNothing);
    expect(find.text('Share'), findsNothing);
  });

  testWidgets('disables formatting while the host uses the image', (
    tester,
  ) async {
    await _pumpScreen(
      tester,
      _FakeStorageLootService(
        storage: _storageWithFile(attached: true),
        loot: LootOverview.empty(),
      ),
    );

    expect(find.text('In use by the host'), findsOneWidget);
    final format = tester.widget<OutlinedButton>(
      find.widgetWithText(OutlinedButton, 'Format image'),
    );
    expect(format.onPressed, isNull);
  });

  testWidgets('disables clearing while reflection is active', (tester) async {
    await _pumpScreen(
      tester,
      _FakeStorageLootService(
        storage: _storageWithFile(),
        loot: _lootWithBytes(reflectionActive: true),
      ),
    );

    expect(find.text('Reflection is active.'), findsOneWidget);
    final clear = tester.widget<TextButton>(
      find.widgetWithText(TextButton, 'Clear'),
    );
    expect(clear.onPressed, isNull);
  });

  testWidgets('lets the user format an unreadable image', (tester) async {
    await _pumpScreen(
      tester,
      _FakeStorageLootService(
        storage: _unreadableStorage(),
        loot: LootOverview.empty(),
      ),
    );

    expect(find.text("Can't read this image."), findsOneWidget);
    expect(find.text('Format image'), findsOneWidget);
  });

  testWidgets('warns when the configured size differs from the image', (
    tester,
  ) async {
    await _pumpScreen(
      tester,
      _FakeStorageLootService(
        storage: _storageWithFile(configuredSizeBytes: 256 * 1024 * 1024),
        loot: LootOverview.empty(),
      ),
    );

    expect(find.textContaining('Configured size: 256 MB'), findsOneWidget);
  });
}
