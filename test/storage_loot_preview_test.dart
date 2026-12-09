import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:tap_ducky/features/storage/loot_preview.dart';

void main() {
  test('byte counts use binary units', () {
    expect(formatByteCount(0), '0 B');
    expect(formatByteCount(1023), '1023 B');
    expect(formatByteCount(1024), '1.0 KB');
    expect(formatByteCount(64 * 1024 * 1024), '64.0 MB');
    expect(formatByteCount(1024 * 1024 * 1024), '1.0 GB');
  });

  test('hex view shows offsets, bytes and an ASCII gutter', () {
    final rendered = formatLootHex(
      Uint8List.fromList(<int>[0x41, 0x42, 0x00, 0x7f]),
    );
    expect(rendered, contains('00000000  41 42 00 7f'));
    expect(rendered, contains('|AB..|'));
  });

  test('hex view groups eight bytes and wraps after sixteen', () {
    final rendered = formatLootHex(
      Uint8List.fromList(List<int>.generate(20, (index) => index)),
    );
    final lines = rendered.trim().split('\n');
    expect(lines, hasLength(2));
    expect(lines[0], contains('00 01 02 03 04 05 06 07  08 09 0a 0b 0c 0d 0e 0f'));
    expect(lines[1], startsWith('00000010'));
  });

  test('ASCII view replaces control bytes but keeps line structure', () {
    final rendered = formatLootAscii(
      Uint8List.fromList(<int>[0x41, 0x00, 0x0a, 0x42, 0x0d]),
    );
    expect(rendered, 'A·\nB');
  });

  test('UTF-16LE view decodes 16-bit little-endian values', () {
    final rendered = formatLootUtf16(
      Uint8List.fromList(<int>[0x41, 0x00, 0x42, 0x00, 0x0a, 0x00]),
    );
    expect(rendered, 'AB\n');
  });

  test('dispatch selects the requested view', () {
    final bytes = Uint8List.fromList(<int>[0x41, 0x00]);
    expect(formatLootPreview(bytes, LootViewMode.ascii), 'A·');
    expect(formatLootPreview(bytes, LootViewMode.utf16), 'A');
    expect(formatLootPreview(bytes, LootViewMode.hex), contains('41 00'));
  });
}
