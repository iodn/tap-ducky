import 'package:flutter_test/flutter_test.dart';
import 'package:tap_ducky/data/models/storage_image_size.dart';

void main() {
  test('the default image size is a preset', () {
    expect(defaultStorageImageSizeBytes, 64 * storageImageMebibyte);
    expect(
      storageImageSizePresets.contains(defaultStorageImageSizeBytes),
      isTrue,
    );
  });

  test('presets are unique, sorted and whole mebibytes', () {
    expect(
      storageImageSizePresets.toSet(),
      hasLength(storageImageSizePresets.length),
    );
    for (var index = 0; index < storageImageSizePresets.length; index++) {
      final size = storageImageSizePresets[index];
      expect(size % storageImageMebibyte, 0);
      if (index > 0) {
        expect(size, greaterThan(storageImageSizePresets[index - 1]));
      }
    }
    expect(storageImageSizePresets.first, 64 * storageImageMebibyte);
    expect(storageImageSizePresets.last, 2048 * storageImageMebibyte);
  });
}
