import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tap_ducky/data/services/storage_loot_service.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('org.kaijinlab.tap_ducky/gadget');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('parses the storage overview and its entries', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'getStorageOverview');
      expect((call.arguments as Map)['limit'], 2000);
      return <String, dynamic>{
        'exists': true,
        'attached': false,
        'executionActive': true,
        'readable': true,
        'path': '/data/user/0/org.kaijinlab.tap_ducky/files/storage.img',
        'totalBytes': 67108864,
        'usedBytes': 2048,
        'freeBytes': 1000,
        'fileCount': 1,
        'directoryCount': 1,
        'truncated': true,
        'configuredSizeBytes': 268435456,
        'entries': <dynamic>[
          <String, dynamic>{
            'name': 'HELLO.TXT',
            'path': 'HELLO.TXT',
            'sizeBytes': 5,
            'directory': false,
            'modifiedEpochMs': 1700000000000,
          },
          <String, dynamic>{
            'name': 'LOGS',
            'path': 'LOGS',
            'sizeBytes': 0,
            'directory': true,
            'modifiedEpochMs': 0,
          },
        ],
      };
    });

    final overview = await StorageLootService().getStorageOverview();
    expect(overview.exists, isTrue);
    expect(overview.attached, isFalse);
    expect(overview.executionActive, isTrue);
    expect(overview.readable, isTrue);
    expect(overview.totalBytes, 67108864);
    expect(overview.truncated, isTrue);
    expect(overview.entries, hasLength(2));
    expect(overview.entries.first.name, 'HELLO.TXT');
    expect(overview.entries.first.sizeBytes, 5);
    expect(overview.entries.first.directory, isFalse);
    expect(overview.entries.first.modified, isNotNull);
    expect(overview.entries.last.directory, isTrue);
    expect(overview.entries.last.modified, isNull);
    expect(overview.usedFraction, closeTo(2048 / 67108864, 0.000001));
    expect(overview.configuredSizeBytes, 268435456);
  });

  test('parses the loot preview as raw bytes', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'getLootOverview');
      expect((call.arguments as Map)['previewLimit'], 4096);
      return <String, dynamic>{
        'exists': true,
        'path': '/data/user/0/org.kaijinlab.tap_ducky/files/loot.bin',
        'sizeBytes': 10,
        'modifiedEpochMs': 1700000000000,
        'preview': Uint8List.fromList(<int>[0x41, 0x00, 0x42]),
        'previewTruncated': true,
        'reflectionActive': true,
      };
    });

    final loot = await StorageLootService().getLootOverview();
    expect(loot.exists, isTrue);
    expect(loot.sizeBytes, 10);
    expect(loot.preview, <int>[0x41, 0x00, 0x42]);
    expect(loot.previewTruncated, isTrue);
    expect(loot.reflectionActive, isTrue);
    expect(loot.modified, isNotNull);
  });

  test('exports files and forwards action results', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      switch (call.method) {
        case 'exportStorageFile':
          expect((call.arguments as Map)['path'], 'HELLO.TXT');
          return '/cache/exports/storage/HELLO.TXT';
        case 'exportLoot':
          return '/cache/exports/loot/loot-1.bin';
        case 'resetStorageImage':
          return true;
        case 'clearLoot':
          return false;
        case 'setStorageImageSize':
          expect((call.arguments as Map)['sizeBytes'], 536870912);
          return true;
      }
      return null;
    });

    final service = StorageLootService();
    expect(
      await service.exportStorageFile('HELLO.TXT'),
      '/cache/exports/storage/HELLO.TXT',
    );
    expect(await service.exportLoot(), '/cache/exports/loot/loot-1.bin');
    expect(await service.resetStorageImage(), isTrue);
    expect(await service.clearLoot(), isFalse);
    expect(await service.setStorageImageSize(536870912), isTrue);
  });

  test('an unavailable platform channel yields empty read models', () async {
    final service = StorageLootService();
    expect((await service.getStorageOverview()).exists, isFalse);
    expect((await service.getLootOverview()).exists, isFalse);
    expect(await service.exportStorageFile('missing.txt'), isNull);
    expect(await service.exportLoot(), isNull);
    expect(await service.resetStorageImage(), isFalse);
    expect(await service.clearLoot(), isFalse);
    expect(await service.setStorageImageSize(67108864), isFalse);
  });
}
