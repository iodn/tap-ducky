import 'package:flutter/services.dart';

import '../models/storage_image_size.dart';

/// One entry in the host-writable FAT16 storage image.
class StorageEntry {
  const StorageEntry({
    required this.name,
    required this.path,
    required this.sizeBytes,
    required this.directory,
    this.modified,
  });

  final String name;
  final String path;
  final int sizeBytes;
  final bool directory;
  final DateTime? modified;

  factory StorageEntry.fromMap(Map<dynamic, dynamic> map) {
    final modifiedMs = _asInt(map['modifiedEpochMs']);
    return StorageEntry(
      name: map['name']?.toString() ?? '',
      path: map['path']?.toString() ?? '',
      sizeBytes: _asInt(map['sizeBytes']),
      directory: _asBool(map['directory']),
      modified: modifiedMs > 0
          ? DateTime.fromMillisecondsSinceEpoch(modifiedMs)
          : null,
    );
  }
}

/// Snapshot of the app-managed USB storage image.
class StorageOverview {
  const StorageOverview({
    required this.exists,
    required this.attached,
    required this.executionActive,
    required this.readable,
    required this.path,
    required this.totalBytes,
    required this.usedBytes,
    required this.freeBytes,
    required this.fileCount,
    required this.directoryCount,
    required this.truncated,
    required this.entries,
    this.configuredSizeBytes = defaultStorageImageSizeBytes,
  });

  const StorageOverview.empty()
      : exists = false,
        attached = false,
        executionActive = false,
        readable = false,
        path = '',
        totalBytes = 0,
        usedBytes = 0,
        freeBytes = 0,
        fileCount = 0,
        directoryCount = 0,
        truncated = false,
        entries = const <StorageEntry>[],
        configuredSizeBytes = defaultStorageImageSizeBytes;

  final bool exists;
  final bool attached;
  final bool executionActive;
  final bool readable;
  final String path;
  final int totalBytes;
  final int usedBytes;
  final int freeBytes;
  final int fileCount;
  final int directoryCount;
  final bool truncated;
  final List<StorageEntry> entries;

  /// Size stored in Settings for the next create or format.
  final int configuredSizeBytes;

  double get usedFraction {
    if (totalBytes <= 0) return 0;
    return (usedBytes / totalBytes).clamp(0.0, 1.0);
  }

  factory StorageOverview.fromMap(Map<dynamic, dynamic> map) {
    final rawEntries = map['entries'];
    return StorageOverview(
      exists: _asBool(map['exists']),
      attached: _asBool(map['attached']),
      executionActive: _asBool(map['executionActive']),
      readable: _asBool(map['readable']),
      path: map['path']?.toString() ?? '',
      totalBytes: _asInt(map['totalBytes']),
      usedBytes: _asInt(map['usedBytes']),
      freeBytes: _asInt(map['freeBytes']),
      fileCount: _asInt(map['fileCount']),
      directoryCount: _asInt(map['directoryCount']),
      truncated: _asBool(map['truncated']),
      configuredSizeBytes: _asInt(map['configuredSizeBytes']) > 0
          ? _asInt(map['configuredSizeBytes'])
          : defaultStorageImageSizeBytes,
      entries: rawEntries is List
          ? rawEntries
              .whereType<Map<dynamic, dynamic>>()
              .map(StorageEntry.fromMap)
              .toList(growable: false)
          : const <StorageEntry>[],
    );
  }
}

/// Snapshot of loot.bin and a bounded raw preview.
class LootOverview {
  const LootOverview({
    required this.exists,
    required this.path,
    required this.sizeBytes,
    required this.modified,
    required this.preview,
    required this.previewTruncated,
    required this.reflectionActive,
  });

  factory LootOverview.empty() {
    return LootOverview(
      exists: false,
      path: '',
      sizeBytes: 0,
      modified: null,
      preview: Uint8List(0),
      previewTruncated: false,
      reflectionActive: false,
    );
  }

  final bool exists;
  final String path;
  final int sizeBytes;
  final DateTime? modified;
  final Uint8List preview;
  final bool previewTruncated;
  final bool reflectionActive;

  factory LootOverview.fromMap(Map<dynamic, dynamic> map) {
    final modifiedMs = _asInt(map['modifiedEpochMs']);
    final rawPreview = map['preview'];
    return LootOverview(
      exists: _asBool(map['exists']),
      path: map['path']?.toString() ?? '',
      sizeBytes: _asInt(map['sizeBytes']),
      modified: modifiedMs > 0
          ? DateTime.fromMillisecondsSinceEpoch(modifiedMs)
          : null,
      preview: rawPreview is Uint8List
          ? rawPreview
          : (rawPreview is List<int>
              ? Uint8List.fromList(rawPreview)
              : Uint8List(0)),
      previewTruncated: _asBool(map['previewTruncated']),
      reflectionActive: _asBool(map['reflectionActive']),
    );
  }
}

/// Flutter side of the Android storage/loot bridge.
class StorageLootService {
  static const MethodChannel _methods = MethodChannel(
    'org.kaijinlab.tap_ducky/gadget',
  );

  Future<StorageOverview> getStorageOverview({int limit = 2000}) async {
    try {
      final value = await _methods.invokeMethod<dynamic>(
        'getStorageOverview',
        <String, dynamic>{'limit': limit},
      );
      if (value is Map) return StorageOverview.fromMap(value);
    } on MissingPluginException {
      // Android-only integration; tests and non-Android targets see an empty
      // overview instead of a framework error.
    }
    return const StorageOverview.empty();
  }

  Future<LootOverview> getLootOverview({int previewLimit = 4096}) async {
    try {
      final value = await _methods.invokeMethod<dynamic>(
        'getLootOverview',
        <String, dynamic>{'previewLimit': previewLimit},
      );
      if (value is Map) return LootOverview.fromMap(value);
    } on MissingPluginException {
      // See above.
    }
    return LootOverview.empty();
  }

  /// Returns the exported cache path, or null when the file could not be read.
  Future<String?> exportStorageFile(String path) async {
    try {
      return await _methods.invokeMethod<String>(
        'exportStorageFile',
        <String, dynamic>{'path': path},
      );
    } on MissingPluginException {
      return null;
    }
  }

  Future<bool> resetStorageImage() async {
    try {
      return await _methods.invokeMethod<bool>('resetStorageImage') ?? false;
    } on MissingPluginException {
      return false;
    }
  }

  Future<bool> setStorageImageSize(int sizeBytes) async {
    try {
      return await _methods.invokeMethod<bool>(
            'setStorageImageSize',
            <String, dynamic>{'sizeBytes': sizeBytes},
          ) ??
          false;
    } on MissingPluginException {
      return false;
    }
  }

  /// Returns the exported cache path, or null when there is no loot file.
  Future<String?> exportLoot() async {
    try {
      return await _methods.invokeMethod<String>('exportLoot');
    } on MissingPluginException {
      return null;
    }
  }

  Future<bool> clearLoot() async {
    try {
      return await _methods.invokeMethod<bool>('clearLoot') ?? false;
    } on MissingPluginException {
      return false;
    }
  }
}

int _asInt(dynamic value) {
  if (value is int) return value;
  if (value is num) return value.toInt();
  return int.tryParse(value?.toString() ?? '') ?? 0;
}

bool _asBool(dynamic value) {
  if (value is bool) return value;
  return value?.toString().toLowerCase() == 'true';
}
