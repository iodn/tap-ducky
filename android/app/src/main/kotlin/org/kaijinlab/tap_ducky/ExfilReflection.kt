package org.kaijinlab.tap_ducky

/**
 * Packs reflected lock-signal bits most-significant-bit first, matching the
 * reference keystroke-reflection encoders (0x80, 0x40, ... 0x01).
 */
internal class ReflectionBitPacker(private val sink: (Byte) -> Unit) {
  private var accumulator = 0
  private var count = 0

  fun addBit(bit: Int) {
    accumulator = (accumulator shl 1) or (bit and 1)
    count++
    if (count == 8) {
      sink(accumulator.toByte())
      accumulator = 0
      count = 0
    }
  }

  fun pendingBits(): Int = count
}
