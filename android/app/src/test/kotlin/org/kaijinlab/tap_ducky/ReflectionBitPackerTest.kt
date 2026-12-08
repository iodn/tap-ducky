package org.kaijinlab.tap_ducky

import org.junit.Assert.assertEquals
import org.junit.Test

class ReflectionBitPackerTest {
  @Test
  fun packsBitsMostSignificantFirst() {
    val bytes = mutableListOf<Byte>()
    val packer = ReflectionBitPacker { bytes.add(it) }
    for (bit in listOf(0, 1, 0, 0, 0, 0, 0, 1)) packer.addBit(bit)
    assertEquals(listOf(0x41.toByte()), bytes)
    assertEquals(0, packer.pendingBits())
  }

  @Test
  fun waitsForAFullByteBeforeEmitting() {
    val bytes = mutableListOf<Byte>()
    val packer = ReflectionBitPacker { bytes.add(it) }
    for (bit in listOf(1, 0, 1)) packer.addBit(bit)
    assertEquals(0, bytes.size)
    assertEquals(3, packer.pendingBits())
    for (bit in listOf(0, 1, 0, 1, 0)) packer.addBit(bit)
    assertEquals(listOf(0xAA.toByte()), bytes)
    assertEquals(0, packer.pendingBits())
  }
}
