package org.kaijinlab.tap_ducky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationTriggerMatcherTest {
  private val payloads = listOf(
    NotificationTriggerMatcher.TriggerPayload("BLE Bluejay Test", "STRING ok"),
    NotificationTriggerMatcher.TriggerPayload("Test", "DELAY 1"),
    NotificationTriggerMatcher.TriggerPayload(
      "Missing parameters",
      "STRING no",
      hasMissingRequiredParameter = true,
    ),
  )

  @Test
  fun matchesPayloadNameAfterUsbCode() {
    val match = NotificationTriggerMatcher.find(
      "hello TDEU BLE Bluejay Test please",
      "TDEU",
      payloads,
    )
    assertEquals("BLE Bluejay Test", match?.payload?.name)
  }

  @Test
  fun isCaseInsensitiveAndPrefersLongestName() {
    assertEquals(
      "Test",
      NotificationTriggerMatcher.find("tdeb test", "TDEB", payloads)?.payload?.name,
    )
    assertEquals(
      "BLE Bluejay Test",
      NotificationTriggerMatcher.find("TDEB ble bluejay test", "TDEB", payloads)
        ?.payload?.name,
    )
  }

  @Test
  fun supportsColonSeparator() {
    assertEquals(
      "Test",
      NotificationTriggerMatcher.find("TDEU: Test", "TDEU", payloads)?.payload?.name,
    )
  }

  @Test
  fun requiresWordBoundaryAndSeparator() {
    assertNull(NotificationTriggerMatcher.find("XTDEU Test", "TDEU", payloads))
    assertNull(NotificationTriggerMatcher.find("TDEUTest", "TDEU", payloads))
    assertNull(NotificationTriggerMatcher.find("TDEU Unknown", "TDEU", payloads))
  }

  @Test
  fun reportsMissingRequiredParameters() {
    val match = NotificationTriggerMatcher.find(
      "TDEB Missing parameters",
      "TDEB",
      payloads,
    )
    assertEquals(true, match?.payload?.hasMissingRequiredParameter)
  }
}
