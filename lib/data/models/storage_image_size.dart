const int storageImageMebibyte = 1024 * 1024;

const int defaultStorageImageSizeBytes = 64 * storageImageMebibyte;

/// Offered image sizes. FAT16 stays within its 65,524-cluster limit across
/// this range by using a larger cluster size for larger volumes.
const List<int> storageImageSizePresets = <int>[
  64 * storageImageMebibyte,
  128 * storageImageMebibyte,
  256 * storageImageMebibyte,
  512 * storageImageMebibyte,
  1024 * storageImageMebibyte,
  2048 * storageImageMebibyte,
];
