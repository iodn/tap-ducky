package org.kaijinlab.tap_ducky

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * App-managed mass-storage image.
 *
 * DuckyScript STORAGE mode needs a disk the target can mount. Android phones
 * cannot hand raw storage to the USB gadget, so TapDucky lends the kernel a
 * private FAT16 image instead. Only this image is ever exposed; phone storage
 * is never reachable through the LUN.
 */
internal object StorageImage {
  const val DEFAULT_SIZE_BYTES: Long = 64L * 1024 * 1024
  const val BYTES_PER_SECTOR = 512
  private const val SECTORS_PER_CLUSTER = 4
  private const val RESERVED_SECTORS = 1
  private const val NUM_FATS = 2
  private const val ROOT_ENTRIES = 512
  private const val ROOT_SECTORS = ROOT_ENTRIES * 32 / BYTES_PER_SECTOR
  private const val MIN_SIZE_BYTES = 1024L * 1024
  private const val MAX_SIZE_BYTES = 2L * 1024 * 1024 * 1024

  /** Create or validate [file]. Returns true when a mountable FAT16 image is ready. */
  fun ensureFat16(file: File, sizeBytes: Long = DEFAULT_SIZE_BYTES): Boolean {
    return try {
      if (file.isFile && file.length() >= MIN_SIZE_BYTES && hasFat16BootSector(file)) {
        true
      } else {
        formatFat16(file, sizeBytes)
      }
    } catch (_: Exception) {
      false
    }
  }

  internal fun hasFat16BootSector(file: File): Boolean {
    if (!file.isFile || file.length() < BYTES_PER_SECTOR) return false
    RandomAccessFile(file, "r").use { raf ->
      val boot = ByteArray(BYTES_PER_SECTOR)
      raf.readFully(boot)
      if (boot[510].toInt() and 0xFF != 0x55 || boot[511].toInt() and 0xFF != 0xAA) return false
      val fatType = String(boot, 54, 8, Charsets.US_ASCII).trim()
      return fatType == "FAT16"
    }
  }

  /**
   * Write a minimal empty FAT16 filesystem. The data area stays sparse so the
   * image costs little until the host or a payload writes files.
   */
  internal fun formatFat16(file: File, sizeBytes: Long): Boolean {
    if (sizeBytes < MIN_SIZE_BYTES || sizeBytes > MAX_SIZE_BYTES) return false
    val totalSectors = (sizeBytes / BYTES_PER_SECTOR).toInt()
    if (totalSectors <= RESERVED_SECTORS + ROOT_SECTORS) return false

    var fatSectors = 1
    var clusters = 0
    while (true) {
      val dataSectors = totalSectors - RESERVED_SECTORS - NUM_FATS * fatSectors - ROOT_SECTORS
      if (dataSectors <= 0) return false
      clusters = dataSectors / SECTORS_PER_CLUSTER
      val needed = ((clusters + 2) * 2 + BYTES_PER_SECTOR - 1) / BYTES_PER_SECTOR
      if (needed <= fatSectors) break
      fatSectors = needed
    }
    if (clusters < 1 || clusters > 65524) return false

    file.parentFile?.mkdirs()
    RandomAccessFile(file, "rw").use { raf ->
      raf.setLength(sizeBytes)
      raf.seek(0)
      raf.write(bootSector(totalSectors, fatSectors))

      val fat = ByteArray(fatSectors * BYTES_PER_SECTOR)
      val fatBuffer = ByteBuffer.wrap(fat).order(ByteOrder.LITTLE_ENDIAN)
      fatBuffer.putShort(0, 0xFFF8.toShort())
      fatBuffer.putShort(2, 0xFFFF.toShort())
      raf.seek(RESERVED_SECTORS.toLong() * BYTES_PER_SECTOR)
      raf.write(fat)
      raf.seek((RESERVED_SECTORS + fatSectors).toLong() * BYTES_PER_SECTOR)
      raf.write(fat)

      val rootOffset = (RESERVED_SECTORS + NUM_FATS * fatSectors).toLong() * BYTES_PER_SECTOR
      raf.seek(rootOffset)
      raf.write(ByteArray(ROOT_SECTORS * BYTES_PER_SECTOR))
      raf.fd.sync()
    }
    return true
  }

  private fun bootSector(totalSectors: Int, fatSectors: Int): ByteArray {
    val boot = ByteArray(BYTES_PER_SECTOR)
    val buffer = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)

    boot[0] = 0xEB.toByte()
    boot[1] = 0x3C
    boot[2] = 0x90.toByte()
    val oem = "TAPDUCKY".toByteArray(Charsets.US_ASCII)
    System.arraycopy(oem, 0, boot, 3, oem.size)

    buffer.putShort(11, BYTES_PER_SECTOR.toShort())
    boot[13] = SECTORS_PER_CLUSTER.toByte()
    buffer.putShort(14, RESERVED_SECTORS.toShort())
    boot[16] = NUM_FATS.toByte()
    buffer.putShort(17, ROOT_ENTRIES.toShort())
    when {
      totalSectors < 0x10000 -> buffer.putShort(19, totalSectors.toShort())
      else -> buffer.putShort(19, 0)
    }
    boot[21] = 0xF8.toByte()
    buffer.putShort(22, fatSectors.toShort())
    buffer.putShort(24, 32)
    buffer.putShort(26, 64)
    buffer.putInt(28, 0)
    if (totalSectors >= 0x10000) buffer.putInt(32, totalSectors)

    boot[36] = 0x80.toByte()
    boot[38] = 0x29
    buffer.putInt(39, 0x54445059) // "TDPY"
    val label = "TAPDUCKY   ".toByteArray(Charsets.US_ASCII)
    System.arraycopy(label, 0, boot, 43, label.size)
    val type = String.format(Locale.US, "%-8s", "FAT16").toByteArray(Charsets.US_ASCII)
    System.arraycopy(type, 0, boot, 54, type.size)
    boot[510] = 0x55
    boot[511] = 0xAA.toByte()
    return boot
  }
}
