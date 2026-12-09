package org.kaijinlab.tap_ducky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DuckyScriptVariablesTest {
  @Test
  fun verifiesReadAndWritePermissionsForAllKnownHak5Variables() {
    val keyboard = KeyboardMapper(KeyboardLayout.LAYOUT_US)
    var configCount = 5
    val variables = DuckyScriptVariables(
      { name -> if (name == "\$_HOST_CONFIGURATION_REQUEST_COUNT") configCount else 1 },
      keyboard::getStrokeForChar,
      seed = 42,
      setConfigCount = { configCount = it },
    )
    val readOnly = DuckyScriptVariables.readOnly
    val unavailable = DuckyScriptVariables.unavailable
    val writable = DuckyScriptVariables.reserved - readOnly - unavailable
    assertEquals(26, readOnly.size)
    assertEquals(23, writable.size)
    assertEquals(0, unavailable.size)
    assertEquals(49, DuckyScriptVariables.reserved.size)

    for (name in readOnly) {
      assertNotNull(name, variables.read(name))
      assertThrows(name, DuckyVariableException::class.java) { variables.write(name, 0) }
    }
    for (name in writable) {
      assertNotNull(name, variables.read(name))
      assertTrue(name, variables.write(name, 0))
      assertEquals(name, 0, variables.read(name))
    }
    for (name in unavailable) {
      assertThrows(name, DuckyVariableException::class.java) { variables.read(name) }
      assertThrows(name, DuckyVariableException::class.java) { variables.write(name, 0) }
    }
  }

  @Test
  fun assigningTheOsVariableOverridesDetectionUntilRestart() {
    val detected = DuckyScriptHostOs.constant("WINDOWS")!!
    val variables = DuckyScriptVariables({ detected }, { null })
    assertEquals(detected, variables.read(DuckyScriptHostOs.variable))
    assertEquals(detected, variables.read(DuckyScriptHostOs.hostVariable))
    assertTrue(variables.write(DuckyScriptHostOs.variable, DuckyScriptHostOs.constant("LINUX")!!))
    assertEquals(DuckyScriptHostOs.constant("LINUX"), variables.read(DuckyScriptHostOs.variable))
    assertEquals(detected, variables.read(DuckyScriptHostOs.hostVariable))
    variables.resetForRestart()
    assertEquals(detected, variables.read(DuckyScriptHostOs.variable))
  }

  @Test
  fun assigningTheConfigurationCountRebasesReads() {
    var count = 9
    val variables = DuckyScriptVariables(
      { name -> if (name == "\$_HOST_CONFIGURATION_REQUEST_COUNT") count else null },
      { null },
      setConfigCount = { count = it },
    )
    assertEquals(9, variables.read("\$_HOST_CONFIGURATION_REQUEST_COUNT"))
    assertTrue(variables.write("\$_HOST_CONFIGURATION_REQUEST_COUNT", 0))
    assertEquals(0, variables.read("\$_HOST_CONFIGURATION_REQUEST_COUNT"))
  }

  @Test
  fun randomAsciiSpecialAndCharUseTheDocumentedSets() {
    val variables = DuckyScriptVariables({ null }, { null }, seed = 7)
    val specials = "!@#\$%^&*()"
    val all = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789" + specials
    repeat(32) {
      assertTrue(variables.read("\$_RANDOM_ASCII_SPECIAL")!!.toChar() in specials)
      assertTrue(variables.read("\$_RANDOM_ASCII_CHAR")!!.toChar() in all)
    }
  }

  @Test
  fun ledOffDisablesBothSupportedIndicatorModes() {
    val variables = DuckyScriptVariables({ null }, { null })
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 0 })
    val system = DuckyScriptVariables.SYSTEM_LEDS_ENABLED
    val activity = DuckyScriptVariables.INJECTING_LEDS_ENABLED
    assertEquals(50L, estimator.estimate("LED_G\nDELAY 20\nLED_R\nDELAY 30\nLED_OFF"))
    assertEquals(0, variables.read(system))
    assertEquals(0, variables.read(activity))
    estimator.estimate("$activity = TRUE")
    assertEquals(0, variables.read(system))
    assertEquals(1, variables.read(activity))
    assertThrows(IllegalArgumentException::class.java) { DuckyScriptParser().parse("LED_OFF 1") }
  }

  @Test
  fun readsAndWritesTheRunActivityIndicatorSetting() {
    val variables = DuckyScriptVariables({ null }, { null })
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 0 })
    val name = DuckyScriptVariables.INJECTING_LEDS_ENABLED
    assertEquals(1, variables.read(name))
    assertEquals(20L, estimator.estimate("$name = FALSE\nIF ($name == FALSE) THEN\nDELAY 20\nEND_IF"))
    assertEquals(0, variables.read(name))
    estimator.estimate("$name = TRUE")
    assertEquals(1, variables.read(name))
  }

  @Test
  fun stringTextSubstitutesRuntimeVariables() {
    val estimator = DuckyScriptEstimator(
      DuckyScriptVariables({ null }, { null }),
      { text, delay -> text.length.toLong() * (10 + delay) },
      { 0 },
    )
    assertEquals(40L, estimator.estimate("VAR \$A = 12\nSTRING x \$A"))
    assertEquals(20L, estimator.estimate("STRING \$?"))
    assertEquals(60L, estimator.estimate("STRING (\$_BUTTON_TIMEOUT)"))
    assertEquals(80L, estimator.estimate("STRING \$UNKNOWN"))
  }

  @Test
  fun parseSpeedAddsPerInstructionTime() {
    fun estimator() = DuckyScriptEstimator(
      DuckyScriptVariables({ null }, { null }),
      { text, delay -> text.length.toLong() * (10 + delay) },
      { 0 },
    )
    assertEquals(25L, estimator().estimate("\$_PAYLOAD_PARSE_SPEED = 5\nDELAY 20"))
    assertEquals(40L, estimator().estimate("\$_PAYLOAD_PARSE_SPEED = 30\nDELAY 20"))
    assertEquals(20L, estimator().estimate("\$_PAYLOAD_PARSE_SPEED = 0\nDELAY 20"))
  }

  @Test
  fun stringDelayFamilyControlsPerCharacterTiming() {
    val textDuration = { text: String, delay: Int -> text.length.toLong() * (10 + delay) }
    val estimator = DuckyScriptEstimator(
      DuckyScriptVariables({ null }, { null }),
      textDuration,
      { 5 },
    )
    assertEquals(20L, estimator.estimate("STRING ab"))
    assertEquals(40L, estimator.estimate("DEFAULT_STRING_DELAY 10\nSTRING ab"))
    assertEquals(40L, estimator.estimate("STRING_DELAY 10\nSTRING ab"))
    assertEquals(60L, estimator.estimate("STRING_DELAY 10\nSTRING ab\nSTRING cd"))
    assertEquals(40L, estimator.estimate("STRING_DELAY 10 xy"))
    assertEquals(60L, estimator.estimate("DEFAULT_STRING_DELAY 10\nSTRING_DELAY 0\nSTRING ab\nSTRING cd"))
    assertEquals(45L, estimator.estimate("DEFAULT_STRING_DELAY 10\nSTRINGLN ab"))
  }

  @Test
  fun rawHidCommandsShareTheKeyTapEstimate() {
    val estimator = DuckyScriptEstimator(
      DuckyScriptVariables({ null }, { null }),
      { text, delay -> text.length.toLong() * (10 + delay) },
      { 5 },
    )
    assertEquals(5L, estimator.estimate("KEYCODE 0x0204"))
    assertEquals(5L, estimator.estimate("MEDIA VOLUME_UP"))
    assertEquals(5L, estimator.estimate("KEY_DOWN 0x04"))
    assertEquals(5L, estimator.estimate("MOD_KEY_UP 0x02 0x04"))
    assertEquals(0L, estimator.estimate("MOD_DOWN 0x02"))
    assertEquals(5L, estimator.estimate("GLOBE F5"))
    assertEquals(5L, estimator.estimate("SYSRQ r"))
    assertEquals(10L, estimator.estimate("ALTCHAR 65"))
    assertEquals(15L, estimator.estimate("ALTSTRING ABC"))
    assertEquals(0L, estimator.estimate("DUCKY_LANG de"))
  }

  @Test
  fun stopPayloadEndsTheWholeRunEvenInsideAFunctionAndTryBlock() {
    val estimator = DuckyScriptEstimator(DuckyScriptVariables({ null }, { null }), { _, _ -> 0 }, { 0 })
    val script = """
      FUNCTION finish()
        STOP_PAYLOAD
        DELAY 50
      END_FUNCTION
      DELAY 20
      TRY
        finish()
      CATCH
        DELAY 100
      END_TRY
      DELAY 200
    """.trimIndent()
    assertEquals(20L, estimator.estimate(script))
    assertThrows(IllegalArgumentException::class.java) { DuckyScriptParser().parse("STOP_PAYLOAD 1") }
  }

  @Test
  fun preservesAcceptedCallbacksWhenClosingButtonInput() {
    val variables = DuckyScriptVariables({ null }, { null })
    variables.defineButtonCallback()
    assertTrue(variables.tryRecordButtonPress(100))
    variables.closeScriptButtonInput()
    assertFalse(variables.canPressScriptButton())
    assertFalse(variables.tryRecordButtonPress(1200))
    assertTrue(variables.beginPendingButtonCallback())
    variables.finishButtonCallback()
    assertFalse(variables.beginPendingButtonCallback())
  }

  @Test
  fun queuesDefinedCallbacksOnlyForAcceptedOptionalPresses() {
    val variables = DuckyScriptVariables({ null }, { null })
    assertEquals(0, variables.read(DuckyScriptVariables.BUTTON_USER_DEFINED))
    assertThrows(DuckyVariableException::class.java) {
      variables.write(DuckyScriptVariables.BUTTON_USER_DEFINED, 1)
    }
    variables.defineButtonCallback()
    assertEquals(1, variables.read(DuckyScriptVariables.BUTTON_USER_DEFINED))
    variables.recordButtonPress(0)
    assertFalse(variables.beginPendingButtonCallback())
    assertTrue(variables.tryRecordButtonPress(1000))
    assertFalse(variables.tryRecordButtonPress(2000))
    assertTrue(variables.beginPendingButtonCallback())
    assertFalse(variables.tryRecordButtonPress(2000))
    variables.finishButtonCallback()
    assertFalse(variables.beginPendingButtonCallback())
    assertTrue(variables.tryRecordButtonPress(2000))
    variables.write(DuckyScriptVariables.BUTTON_USER_DEFINED, 0)
    assertFalse(variables.beginPendingButtonCallback())
    assertEquals(0, variables.read(DuckyScriptVariables.BUTTON_USER_DEFINED))
  }

  @Test
  fun estimatesButtonDefinitionsWithoutRunningTheirBodies() {
    val variables = DuckyScriptVariables({ null }, { null })
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 0 })
    val script = """
      BUTTON_DEF
        DELAY 500
      END_BUTTON
      IF ${'$'}_BUTTON_USER_DEFINED THEN
        DELAY 20
      END_IF
    """.trimIndent()
    assertEquals(20L, estimator.estimate(script))
    for (invalid in listOf("BUTTON_DEF\nDELAY 20", "END_BUTTON", "BUTTON_DEF\nBUTTON_DEF\nEND_BUTTON\nEND_BUTTON")) {
      assertThrows(IllegalArgumentException::class.java) { DuckyScriptParser().parse(invalid) }
    }
  }

  @Test
  fun debouncesManualButtonPressesEvenAfterTheScriptClearsTheFlag() {
    val variables = DuckyScriptVariables({ null }, { null })
    assertTrue(variables.tryRecordButtonPress(100))
    assertEquals(1, variables.read("\$_BUTTON_PUSH_RECEIVED"))
    variables.write("\$_BUTTON_PUSH_RECEIVED", 0)
    assertFalse(variables.tryRecordButtonPress(1099))
    assertEquals(0, variables.read("\$_BUTTON_PUSH_RECEIVED"))
    assertTrue(variables.tryRecordButtonPress(1100))
    assertEquals(1, variables.read("\$_BUTTON_PUSH_RECEIVED"))
  }

  @Test
  fun identifiesButtonPollingBeforeTheFirstCommandRuns() {
    val parser = DuckyScriptParser()
    val flag = DuckyScriptVariables.BUTTON_PUSH_RECEIVED

    parser.parse("DEFINE #PRESSED $flag\nDELAY 500\nIF (#PRESSED) THEN\nDELAY 20\nEND_IF")
    assertTrue(parser.readsButtonPress)

    val variables = DuckyScriptVariables({ null }, { null })
    assertTrue(variables.tryRecordButtonPress(100))
    assertEquals(1, ExpressionEvaluator(variables::read).evaluate(flag, emptyMap()))

    parser.parse("REM $flag\nSTRING $flag\n$flag = FALSE\nVAR \$copy = ${flag}_OTHER")
    assertFalse(parser.readsButtonPress)
  }

  @Test
  fun checksStoredScancodeValuesBeforeEstimatingAKeyTap() {
    val variables = DuckyScriptVariables({ null }, { null })
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 23 })
    val german = KeyboardMapper(KeyboardLayout.LAYOUT_DE)
    val mappedAtSign = german.getStrokeForChar('@')
    assertEquals(KeyStroke(modifiers = 0x40, keyCode = 0x14), mappedAtSign)
    assertEquals(mappedAtSign, decodeDuckyKeyStroke(0x4014))
    assertEquals(23L, estimator.estimate("VAR \$scancode = 0x4014\nINJECT_VAR \$scancode"))
    for (value in listOf("0x4000", "0xff", "0x10004")) {
      assertThrows(DuckyVariableException::class.java) { estimator.estimate("INJECT_VAR $value") }
    }
  }

  @Test
  fun appliesScriptTimingToPausesWithoutScalingKeyTapEstimates() {
    val estimator = DuckyScriptEstimator(
      DuckyScriptVariables({ null }, { null }),
      { _, _ -> 0 },
      { 7 },
      delayMultiplier = 2.0,
    )
    assertEquals(207L, estimator.estimate("DELAY 100\nENTER"))
  }

  @Test
  fun estimatesDefaultDelaySetFromAnExpression() {
    val estimator = DuckyScriptEstimator(DuckyScriptVariables({ null }, { null }), { _, _ -> 0 }, { 0 })
    val script = """
      VAR ${'$'}step = 60
      DEFAULT_DELAY (${'$'}step + 20)
      DELAY 20
      DEFAULTDELAY 0
      DELAY 20
    """.trimIndent()
    assertEquals(200L, estimator.estimate(script))
    assertThrows(DuckyExpressionSyntaxException::class.java) { DuckyScriptParser().parse("DEFAULT_DELAY") }
  }

  @Test
  fun exfilModeToggleDrivesTheReflectionCallback() {
    val states = mutableListOf<Boolean>()
    val variables = DuckyScriptVariables({ null }, { null }, setExfilReflection = {
      states.add(it)
      true
    })
    assertEquals(0, variables.read("\$_EXFIL_MODE_ENABLED"))
    assertTrue(variables.write("\$_EXFIL_MODE_ENABLED", 1))
    assertEquals(1, variables.read("\$_EXFIL_MODE_ENABLED"))
    assertEquals(listOf(true), states)
    assertTrue(variables.write("\$_EXFIL_MODE_ENABLED", 0))
    assertEquals(listOf(true, false), states)
    assertTrue(variables.write("\$_EXFIL_MODE_ENABLED", 1))
    variables.resetForRestart()
    assertEquals(0, variables.read("\$_EXFIL_MODE_ENABLED"))
    assertEquals(listOf(true, false, true, false), states)
  }

  @Test
  fun storageVariablesExposeActivityTimeoutAndLedFlags() {
    val variables = DuckyScriptVariables({ null }, { null })
    assertEquals(1000, variables.storageActivityTimeoutMs())
    assertTrue(variables.write("\$_STORAGE_ACTIVITY_TIMEOUT", 2500))
    assertEquals(2500, variables.storageActivityTimeoutMs())
    assertTrue(variables.write("\$_STORAGE_LEDS_ENABLED", 0))
    assertEquals(0, variables.read("\$_STORAGE_LEDS_ENABLED"))
    variables.resetForRestart()
    assertEquals(1000, variables.storageActivityTimeoutMs())
    assertEquals(1, variables.read("\$_STORAGE_LEDS_ENABLED"))
  }

  @Test
  fun jitterPicksARandomDelayUpToTheConfiguredMaximum() {
    val variables = DuckyScriptVariables({ null }, { null }, seed = 5)
    assertEquals(0, variables.interKeyDelayMs(0))
    assertFalse(variables.jitterActive())
    assertTrue(variables.write("\$_JITTER_ENABLED", 1))
    assertTrue(variables.jitterActive())
    assertTrue(variables.write("\$_JITTER_MAX", 20))
    repeat(32) {
      val delay = variables.interKeyDelayMs(0)
      assertTrue("delay=$delay", delay in 0..20)
    }
    assertEquals(30, variables.interKeyDelayMs(30))
    assertTrue(variables.write("\$_JITTER_ENABLED", 0))
    assertFalse(variables.jitterActive())
    assertEquals(0, variables.interKeyDelayMs(0))
  }

  @Test
  fun rejectsUnsupportedWritesBeforeRunningAnyCommands() {
    for (assignment in listOf("\$_CURRENT_ATTACKMODE = 1")) {
      val error = assertThrows(DuckyExpressionSyntaxException::class.java) {
        DuckyScriptParser().parse("STRING sample\n$assignment")
      }
      assertEquals(2, error.lineNumber)
      assertTrue(error.message!!.contains("read-only"))
    }
  }

  @Test
  fun keepsTheSystemAndActivityIndicatorsIndependent() {
    val variables = DuckyScriptVariables({ null }, { null })
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 0 })
    val system = DuckyScriptVariables.SYSTEM_LEDS_ENABLED
    val activity = DuckyScriptVariables.INJECTING_LEDS_ENABLED
    assertEquals(1, variables.read(system))
    assertEquals(20L, estimator.estimate("$system = FALSE\nIF ( !$system && $activity ) THEN\nDELAY 20\nEND_IF"))
    assertEquals(0, variables.read(system))
    assertEquals(1, variables.read(activity))
  }

  @Test
  fun enablesAndDisablesOptionalButtonPressesWithoutSuppressingExplicitWaits() {
    val variables = DuckyScriptVariables({ null }, { null })
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 0 })
    assertEquals(1, variables.read("\$_BUTTON_ENABLED"))
    estimator.estimate("DISABLE_BUTTON")
    assertEquals(0, variables.read("\$_BUTTON_ENABLED"))
    assertFalse(variables.tryRecordButtonPress(100))
    estimator.estimate("WAIT_FOR_BUTTON_PRESS")
    assertEquals(1, variables.read("\$_BUTTON_PUSH_RECEIVED"))
    estimator.estimate("ENABLE_BUTTON")
    assertEquals(1, variables.read("\$_BUTTON_ENABLED"))
    assertTrue(variables.tryRecordButtonPress(100))
    estimator.estimate("\$_BUTTON_ENABLED = FALSE")
    assertFalse(variables.tryRecordButtonPress(2000))
  }

  @Test
  fun reportsMisspelledInternalVariablesWhilePreservingAssignedNames() {
    val variables = DuckyScriptVariables({ null }, { null })
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 0 })
    val error = assertThrows(DuckyVariableException::class.java) {
      estimator.estimate("IF (\$_BUTTON_TIMEOT == 0) THEN\nDELAY 100\nEND_IF")
    }
    assertEquals("Unknown internal variable '\$_BUTTON_TIMEOT'", error.message)
    assertEquals(25L, estimator.estimate("VAR \$_LOCAL = 25\nDELAY \$_LOCAL + \$unset"))
  }

  @Test
  fun respectsInclusiveRangesAndKeepsRandomStatePerRun() {
    val variables = DuckyScriptVariables({ null }, { null }, seed = 42)
    repeat(20) { assertTrue(variables.read("\$_RANDOM_INT")!! in 0..9) }
    variables.write("\$_RANDOM_MAX", 65535)
    variables.write("\$_RANDOM_MIN", 65535)
    assertEquals(65535, variables.read("\$_RANDOM_INT"))
    assertEquals(42, variables.read("\$_RANDOM_SEED"))
    assertTrue(variables.write("\$_RANDOM_SEED", 7))
    assertEquals(7, variables.read("\$_RANDOM_SEED"))
    assertEquals(0, DuckyScriptVariables({ null }, { null }).read("\$_RANDOM_MIN"))
  }

  @Test
  fun readsFullRangeAndAsciiRandomValuesWithoutUsingTheKeyboardLayout() {
    val variables = DuckyScriptVariables({ null }, { null }, seed = 42)
    val evaluator = ExpressionEvaluator(variables::read)
    variables.write("\$_RANDOM_MAX", 0)
    val fullRangeValues = List(64) { evaluator.evaluate("\$_RANDOM_UINT16", emptyMap()) }
    assertTrue(fullRangeValues.all { it in 0..65535 })
    assertTrue(fullRangeValues.any { it > 255 })
    assertEquals(0, evaluator.evaluate("\$_RANDOM_INT", emptyMap()))

    val asciiRanges = mapOf(
      "\$_RANDOM_ASCII_LOWER_LETTER" to ('a'..'z').toList(),
      "\$_RANDOM_ASCII_UPPER_LETTER" to ('A'..'Z').toList(),
      "\$_RANDOM_ASCII_LETTER" to ('a'..'z') + ('A'..'Z'),
      "\$_RANDOM_ASCII_NUMBER" to ('0'..'9').toList(),
    )
    for ((name, characters) in asciiRanges) {
      repeat(64) {
        val code = evaluator.evaluate(name, emptyMap())
        assertTrue("$name returned $code", characters.any { it.code == code })
      }
    }
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 0 })
    assertTrue(estimator.estimate("VAR \$digit = \$_RANDOM_ASCII_NUMBER\nDELAY (\$digit - 47)") in 1L..10L)
  }

  @Test
  fun exposesLayoutModifiersWithStoredKeycodes() {
    val variables = DuckyScriptVariables({ null }, { c ->
      if (c == 'A') KeyStroke(2, 4) else null
    })
    val evaluator = ExpressionEvaluator(variables::read)
    val code = evaluator.evaluate("\$_RANDOM_UPPER_LETTER_KEYCODE", emptyMap())
    val command = DuckyScriptParser().parse("INJECT_VAR \$saved").single()
    assertEquals(CommandType.INJECT_VAR, command.type)
    assertEquals(0x0204, evaluator.evaluate(command.args.single(), mapOf("\$saved" to code)))
  }

  @Test
  fun exposesSwappedUsbIdentityAndRejectsUnsupportedReads() {
    val variables = DuckyScriptVariables(
      { name -> hak5UsbId("0x1234").takeIf { name == "\$_CURRENT_VID" } },
      { null },
    )
    val evaluator = ExpressionEvaluator(variables::read)
    assertEquals(1, evaluator.evaluate("\$_CURRENT_VID == 0x3412", emptyMap()))
    assertEquals(0x3412, hak5UsbId(" 0X1234 "))
    assertNull(hak5UsbId("0x10000"))
    assertThrows(DuckyVariableException::class.java) {
      evaluator.evaluate("\$_NUMLOCK_ON", emptyMap())
    }
    assertThrows(IllegalArgumentException::class.java) {
      DuckyScriptParser().parse("\$_CURRENT_PID = 0")
    }
  }

  @Test
  fun distinguishesConfirmedOffModeFromAProbeFailure() {
    val keyboard = GadgetManager.SessionProbe.Bound(
      "keyboard", "/dev/hidg0", null, null, "not attached", false,
    )
    assertNull(keyboard.scriptAttackMode)
    assertEquals(1, keyboard.copy(storage = false).scriptAttackMode)
    assertEquals(3, keyboard.copy(storage = true).scriptAttackMode)
    val storage = GadgetManager.SessionProbe.StorageOnly(vid = 0x3412, pid = 0x7856)
    assertEquals(2, storage.scriptAttackMode)
    assertEquals(0x3412, storage.vid)
    assertEquals(0x7856, storage.pid)
    assertEquals(0, GadgetManager.SessionProbe.Unbound.scriptAttackMode)
    assertNull(GadgetManager.SessionProbe.Unknown.scriptAttackMode)
  }

  @Test
  fun surfacesUnreadableInternalVariablesInConditions() {
    val variables = DuckyScriptVariables({ null }, { null })
    val evaluator = ExpressionEvaluator(variables::read)
    variables.write("\$_RANDOM_MIN", 10)

    val invalidReads = mapOf(
      "\$_RANDOM_INT" to "\$_RANDOM_MIN exceeds \$_RANDOM_MAX",
      "\$_RANDOM_UPPER_LETTER_KEYCODE" to
        "No single-stroke characters for \$_RANDOM_UPPER_LETTER_KEYCODE in the selected layout",
      "\$_CURRENT_VID" to "\$_CURRENT_VID is unavailable for the current USB gadget",
      "\$_NUMLOCK_ON" to "\$_NUMLOCK_ON is unavailable for the current USB gadget",
      "\$_STORAGE_ACTIVE" to "\$_STORAGE_ACTIVE is unavailable for the current USB gadget",
    )
    for ((variable, expectedMessage) in invalidReads) {
      val error = assertThrows(DuckyVariableException::class.java) {
        evaluator.evaluate("$variable == 0", emptyMap())
      }
      assertEquals(expectedMessage, error.message)
    }
    assertEquals(1, evaluator.evaluate("\$_RANDOM_MIN == 10", emptyMap()))
  }

  @Test
  fun evaluatesHak5UnsignedBitwiseExpressions() {
    val evaluator = ExpressionEvaluator()
    val assignment = DuckyScriptParser().parse(
      "\$VID = (((\$VID >> 8) & 0x00FF) | ((\$VID << 8) & 0xFF00))",
    ).single()
    assertEquals(0x05ac, evaluator.evaluate(assignment.args[1], mapOf("\$VID" to 0xac05)))
    assertEquals(0x7fff, evaluator.evaluate("0xffff >> 1", emptyMap()))
    assertEquals(0, evaluator.evaluate("0x8000 << 1", emptyMap()))
    assertEquals(0, evaluator.evaluate("0xffff >> 32", emptyMap()))
    assertEquals(32768, evaluator.evaluate("1 << 15", emptyMap()))
    assertEquals(0, evaluator.evaluate("1 << 16", emptyMap()))
    assertEquals(0, evaluator.evaluate("0xffff >> (65535 + 1)", emptyMap()))
    assertEquals(0, evaluator.evaluate("1 << -65536", emptyMap()))
    assertEquals(1, evaluator.evaluate("(1 | 2 & 6) == 3 && 1 << 2 + 1 == 8", emptyMap()))
  }

  @Test
  fun estimatesDelayFromInternalVariablesAcrossAConditionalLoop() {
    val estimator = DuckyScriptEstimator(
      DuckyScriptVariables(
        { if (it == "\$_CURRENT_VID") hak5UsbId("0x05ac") else null },
        { null },
        seed = 42,
      ),
      { _, _ -> error("This script contains no text commands") },
      { error("This script contains no key commands") },
    )
    val script = """
      ${'$'}_RANDOM_MIN = 2
      ${'$'}_RANDOM_MAX = 2
      VAR ${'$'}count = ${'$'}_RANDOM_INT
      IF (${'$'}_CURRENT_VID == 0xac05) THEN
        WHILE (${'$'}count > 0)
          DELAY ((${'$'}count << 4) + 20)
          ${'$'}count = ${'$'}count - 1
        END_WHILE
      ELSE
        DELAY 1000
      END_IF
    """.trimIndent()
    assertEquals(88L, estimator.estimate(script))
  }

  @Test
  fun evaluatesAllFunctionArgumentsInTheCallerScope() {
    val estimator = DuckyScriptEstimator(DuckyScriptVariables({ null }, { null }), { _, _ -> 0 }, { 0 })
    val script = """
      FUNCTION applyDelay(${'$'}duration, ${'$'}pause)
        DELAY ${'$'}pause
      END_FUNCTION
      FUNCTION nested(${'$'}duration)
        applyDelay(120, ${'$'}duration)
      END_FUNCTION
      VAR ${'$'}duration = 33
      nested(45)
      applyDelay(120, ${'$'}duration)
    """.trimIndent()
    assertEquals(78L, estimator.estimate(script))
  }

  @Test
  fun evaluatesFunctionResultsAndTheirVariableChangesInOrder() {
    val estimator = DuckyScriptEstimator(DuckyScriptVariables({ null }, { null }), { _, _ -> 0 }, { 0 })
    val script = """
      VAR ${'$'}total = 0
      FUNCTION change()
        ${'$'}total = ${'$'}total + 2
        DELAY 10
        RETURN 3
      END_FUNCTION
      FUNCTION scoped(${'$'}extra)
        RETURN (change() + ${'$'}total + ${'$'}extra)
      END_FUNCTION
      scoped(4)
      VAR ${'$'}result = ${'$'}?
      IF ((change() == 3) AND (${'$'}result == 9)) THEN
        DELAY ${'$'}total
      END_IF
      VAR ${'$'}pause = change()
      DELAY ${'$'}pause
    """.trimIndent()
    assertEquals(37L, estimator.estimate(script))
  }

  @Test
  fun propagatesStopAndReportsUndefinedFunctionsInConditions() {
    val estimator = DuckyScriptEstimator(DuckyScriptVariables({ null }, { null }), { _, _ -> 0 }, { 0 })
    val stop = """
      FUNCTION finish()
        STOP_PAYLOAD
      END_FUNCTION
      DELAY 30
      IF finish() THEN
        DELAY 100
      END_IF
      DELAY 200
    """.trimIndent()
    assertEquals(30L, estimator.estimate(stop))
    val error = assertThrows(DuckyExpressionSyntaxException::class.java) {
      estimator.estimate("REM sample\nIF missing() THEN\nEND_IF")
    }
    assertEquals(2, error.lineNumber)
    assertEquals("Function 'missing' is not declared", error.message)
  }

  @Test
  fun validatesExpressionCallsBeforeExecutionAndAcceptsForwardDeclarations() {
    val script = """
      DELAY (duration() + 1)
      FUNCTION duration()
        RETURN 19
      END_FUNCTION
    """.trimIndent()
    val estimator = DuckyScriptEstimator(DuckyScriptVariables({ null }, { null }), { _, _ -> 0 }, { 0 })
    assertEquals(20L, estimator.estimate(script))

    val invalid = "$script\nIF FALSE THEN\n  DELAY Duration()\nEND_IF"
    val error = assertThrows(DuckyExpressionSyntaxException::class.java) {
      DuckyScriptParser().parse(invalid)
    }
    assertEquals(6, error.lineNumber)
    assertEquals("Function 'Duration' is not declared", error.message)
  }

  @Test
  fun usesTheSameVariableNamesForDeclarationsAssignmentsAndReads() {
    val estimator = DuckyScriptEstimator(DuckyScriptVariables({ null }, { null }), { _, _ -> 0 }, { 0 })
    val script = """
      VAR ${'$'}2seconds
      ${'$'}2seconds = 2000
      VAR ${'$'}pause ${'$'}2seconds + 30
      DELAY ${'$'}pause
    """.trimIndent()
    assertEquals(2030L, estimator.estimate(script))

    for (line in listOf("VAR \$bad-name = 20", "VAR \$pause =", "\$pause =", "DELAY \$", "DELAY \$délai")) {
      val error = assertThrows(DuckyExpressionSyntaxException::class.java) {
        estimator.estimate("REM sample\n$line")
      }
      assertEquals(2, error.lineNumber)
    }
  }

  @Test
  fun readsVariablesInElseIfConditionsWithSpacesOrTabs() {
    val estimator = DuckyScriptEstimator(DuckyScriptVariables({ null }, { null }), { _, _ -> 0 }, { 0 })
    val script = """
      IF FALSE THEN
        DELAY 1000
      ELSE   IF (${'$'}_CURRENT_PID == 0) THEN
        DELAY 20
      ELSE
        DELAY 2000
      END_IF
    """.trimIndent()
    val error = assertThrows(DuckyVariableException::class.java) { estimator.estimate(script) }
    assertEquals("\$_CURRENT_PID is unavailable for the current USB gadget", error.message)
    val available = DuckyScriptVariables({ 0 }, { null })
    val tabbed = script.replace("ELSE   IF", "ELSE\tIF")
    assertEquals(20L, DuckyScriptEstimator(available, { _, _ -> 0 }, { 0 }).estimate(tabbed))
  }

  @Test
  fun evaluatesPayloadStudioWordOperatorsInVariableAssignmentsAndConditions() {
    val estimator = DuckyScriptEstimator(DuckyScriptVariables({ null }, { null }), { _, _ -> 0 }, { 0 })
    val script = """
      VAR ${'$'}OR = 5
      VAR ${'$'}ready = (2 AND ${'$'}OR)
      IF (FALSE OR (${'$'}ready and TRUE)) THEN
        DELAY 20
      END_IF
      DELAY (TRUE OR (FALSE AND FALSE))
    """.trimIndent()
    assertEquals(21L, estimator.estimate(script))
    assertEquals(1, ExpressionEvaluator().evaluate("TRUE OR FALSE AND FALSE", emptyMap()))
    assertThrows(DuckyExpressionSyntaxException::class.java) {
      DuckyScriptParser().parse("DELAY 2 CANDY 3")
    }
  }

  @Test
  fun reportsMissingConditionsAtTheirSourceLine() {
    for (condition in listOf("IF THEN", "ELSE  IF () THEN", "WHILE DO")) {
      val missing = assertThrows(DuckyExpressionSyntaxException::class.java) {
        DuckyScriptParser().parse("REM sample\n$condition")
      }
      assertEquals(2, missing.lineNumber)
      assertEquals("Expected a condition", missing.message)
    }
  }

  @Test
  fun rejectsOutOfRangeRandomBoundsBeforeClampingUserVariables() {
    val variables = DuckyScriptVariables({ null }, { null })
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 0 })
    for ((name, value) in listOf("\$_RANDOM_MIN" to -1, "\$_RANDOM_MAX" to 65536)) {
      val error = assertThrows(DuckyVariableException::class.java) {
        estimator.estimate("$name = $value")
      }
      assertEquals("$name requires a value from 0 to 65535, got $value", error.message)
    }
    assertEquals(0, variables.read("\$_RANDOM_MIN"))
    assertEquals(9, variables.read("\$_RANDOM_MAX"))
    assertEquals(65535L, estimator.estimate("VAR \$pause = 65536\nDELAY \$pause"))
  }

  @Test
  fun rejectsOversizedIntegersInAssignmentsAndConditions() {
    val estimator = DuckyScriptEstimator(DuckyScriptVariables({ null }, { null }), { _, _ -> 0 }, { 0 })
    for (literal in listOf("2147483648", "0x100000000", "0x")) {
      val error = assertThrows(DuckyScriptValueException::class.java) {
        estimator.estimate("\$_RANDOM_MIN = $literal")
      }
      assertEquals("Invalid or out-of-range integer literal: $literal", error.message)
    }
    assertThrows(DuckyScriptValueException::class.java) {
      estimator.estimate("IF (0x100000000 == 0) THEN\nDELAY 20\nEND_IF")
    }
    assertEquals(65535, ExpressionEvaluator().evaluate("0xff00 | 255", emptyMap()))
  }

  @Test
  fun rejectsIncompleteExpressionsInsteadOfUsingTheirPrefix() {
    val variables = DuckyScriptVariables({ null }, { null })
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 0 })
    for (expression in listOf("5 6", "(5 + 6", "5 +", "5 @ 6")) {
      assertThrows(DuckyScriptValueException::class.java) {
        estimator.estimate("\$_RANDOM_MAX = $expression")
      }
      assertEquals(9, variables.read("\$_RANDOM_MAX"))
    }
    val error = assertThrows(DuckyExpressionSyntaxException::class.java) {
      estimator.estimate("IF FALSE THEN\nDELAY 30\nELSE IF (1 == 1) 0 THEN\nDELAY 20\nEND_IF")
    }
    assertEquals(3, error.lineNumber)
    assertEquals(11, ExpressionEvaluator().evaluate("(5 + 6)", emptyMap()))
  }

  @Test
  fun checksSyntaxInUnreachableBranchesBeforeReadingUsbVariables() {
    val variables = DuckyScriptVariables({ error("USB cannot be read during syntax checks") }, { null })
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 0 })
    val script = """
      VAR ${'$'}vendor = ${'$'}_CURRENT_VID
      IF FALSE THEN
        DELAY (100 + 20
      END_IF
    """.trimIndent()
    val error = assertThrows(DuckyExpressionSyntaxException::class.java) { estimator.estimate(script) }
    assertEquals(3, error.lineNumber)
    assertEquals("Missing closing parenthesis in expression", error.message)
    assertEquals(CommandType.STRING, DuckyScriptParser().parse("STRING (literal text").single().type)
  }

  @Test
  fun reportsZeroDivisorsOnlyWhenExpressionsAreEvaluated() {
    val estimator = DuckyScriptEstimator(DuckyScriptVariables({ null }, { null }), { _, _ -> 0 }, { 0 })
    assertEquals(30L, estimator.estimate("VAR \$rate = 2\nDELAY 60 / \$rate"))
    assertEquals(20L, estimator.estimate("IF FALSE THEN\nDELAY 1 / 0\nEND_IF\nDELAY 20"))
    for ((operator, message) in listOf("/" to "Division", "%" to "Remainder")) {
      val error = assertThrows(DuckyScriptValueException::class.java) {
        estimator.estimate("VAR \$rate = 0\nIF (60 $operator \$rate == 0) THEN\nDELAY 20\nEND_IF")
      }
      assertEquals("$message by zero in expression", error.message)
    }
  }

  @Test
  fun estimatesTheConfirmedButtonPathAndAllowsClearingTheFlag() {
    val variables = DuckyScriptVariables({ null }, { null })
    val estimator = DuckyScriptEstimator(variables, { _, _ -> 0 }, { 0 })
    val script = """
      IF ${'$'}_BUTTON_PUSH_RECEIVED THEN
        DELAY 1000
      END_IF
      WAIT_FOR_BUTTON_PRESS
      IF ${'$'}_BUTTON_PUSH_RECEIVED THEN
        DELAY 20
      END_IF
      ${'$'}_BUTTON_PUSH_RECEIVED = FALSE
    """.trimIndent()
    assertEquals(20L, estimator.estimate(script))
    assertEquals(0, variables.read("\$_BUTTON_PUSH_RECEIVED"))
    assertThrows(IllegalArgumentException::class.java) {
      DuckyScriptParser().parse("WAIT_FOR_BUTTON_PRESS 1")
    }
  }

  @Test
  fun appliesTheCurrentButtonTimeoutOnlyAfterAConfirmedPress() {
    val variables = DuckyScriptVariables({ null }, { null })
    assertEquals(1000, variables.read("\$_BUTTON_TIMEOUT"))
    variables.write("\$_BUTTON_PUSH_RECEIVED", 1)
    assertEquals(0L, variables.buttonCooldownRemainingMs(100))

    variables.recordButtonPress(500)
    variables.write("\$_BUTTON_PUSH_RECEIVED", 0)
    assertEquals(750L, variables.buttonCooldownRemainingMs(750))
    assertEquals(0L, variables.buttonCooldownRemainingMs(1500))

    variables.write("\$_BUTTON_TIMEOUT", 400)
    assertEquals(150L, variables.buttonCooldownRemainingMs(750))
    variables.write("\$_BUTTON_TIMEOUT", 0)
    assertEquals(0L, variables.buttonCooldownRemainingMs(750))
    assertThrows(DuckyVariableException::class.java) { variables.write("\$_BUTTON_TIMEOUT", -1) }
  }

  @Test(timeout = 5000)
  fun acceptsOneConfirmationFromTheOwningRunAfterCooldown() {
    val prompt = DuckyButtonPrompt("active-run", "current-prompt", availableAtMs = 1000)
    assertFalse(prompt.confirm("other-run", "current-prompt", nowMs = 2000))
    assertFalse(prompt.confirm("active-run", "older-prompt", nowMs = 2000))
    assertFalse(prompt.confirm("active-run", "current-prompt", nowMs = 999))
    assertNull(prompt.confirmedAtMs)
    assertTrue(prompt.confirm("active-run", "current-prompt", nowMs = 180_000))
    assertFalse(prompt.confirm("active-run", "current-prompt", nowMs = 180_100))
    assertEquals(180_000L, prompt.awaitConfirmation())

    val cancelled = DuckyButtonPrompt("active-run", "next-prompt", availableAtMs = 2000)
    cancelled.cancel()
    assertFalse(cancelled.confirm("active-run", "next-prompt", nowMs = 2000))
    assertNull(cancelled.awaitConfirmation())
  }
}
