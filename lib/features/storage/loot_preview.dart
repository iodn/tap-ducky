import 'dart:typed_data';

enum LootViewMode { hex, ascii, utf16 }

String formatByteCount(int bytes) {
  if (bytes < 1024) return '$bytes B';
  final kilobytes = bytes / 1024;
  if (kilobytes < 1024) return '${_trimValue(kilobytes)} KB';
  final megabytes = kilobytes / 1024;
  if (megabytes < 1024) return '${_trimValue(megabytes)} MB';
  return '${_trimValue(megabytes / 1024)} GB';
}

String _trimValue(double value) {
  if (value >= 100) return value.toStringAsFixed(0);
  return value.toStringAsFixed(1);
}

/// Render the raw loot bytes in the selected view.
///
/// EXFIL writes 16-bit little-endian values and keystroke reflection writes
/// packed lock bits, so there is no single correct text decoding; the viewer
/// intentionally exposes the raw bytes and both useful interpretations.
String formatLootPreview(Uint8List bytes, LootViewMode mode) {
  switch (mode) {
    case LootViewMode.hex:
      return formatLootHex(bytes);
    case LootViewMode.ascii:
      return formatLootAscii(bytes);
    case LootViewMode.utf16:
      return formatLootUtf16(bytes);
  }
}

String formatLootHex(Uint8List bytes) {
  final builder = StringBuffer();
  for (var offset = 0; offset < bytes.length; offset += 16) {
    final end = offset + 16 > bytes.length ? bytes.length : offset + 16;
    final hex = StringBuffer();
    final ascii = StringBuffer();
    for (var index = offset; index < end; index++) {
      final byte = bytes[index];
      hex.write(byte.toRadixString(16).padLeft(2, '0'));
      hex.write(index - offset == 7 ? '  ' : ' ');
      ascii.write(byte >= 0x20 && byte <= 0x7e ? String.fromCharCode(byte) : '.');
    }
    builder.writeln(
      '${offset.toRadixString(16).padLeft(8, '0')}  '
      '${hex.toString().padRight(50)} |$ascii|',
    );
  }
  return builder.toString();
}

String formatLootAscii(Uint8List bytes) {
  final builder = StringBuffer();
  for (final byte in bytes) {
    if (byte == 0x0a) {
      builder.write('\n');
    } else if (byte == 0x0d) {
      continue;
    } else if (byte == 0x09) {
      builder.write('\t');
    } else if (byte >= 0x20 && byte <= 0x7e) {
      builder.writeCharCode(byte);
    } else {
      builder.write('·');
    }
  }
  return builder.toString();
}

String formatLootUtf16(Uint8List bytes) {
  final units = <int>[];
  for (var index = 0; index + 1 < bytes.length; index += 2) {
    units.add(bytes[index] | (bytes[index + 1] << 8));
  }
  final builder = StringBuffer();
  for (final rune in String.fromCharCodes(units).runes) {
    if (rune == 0x0a) {
      builder.write('\n');
    } else if (rune == 0x0d) {
      continue;
    } else if (rune == 0x09) {
      builder.write('\t');
    } else if (rune >= 0x20) {
      builder.writeCharCode(rune);
    } else {
      builder.write('·');
    }
  }
  return builder.toString();
}
