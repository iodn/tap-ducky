package org.kaijinlab.tap_ducky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DuckyScriptParserTest {
  @Test
  fun rejectsButtonDefinitionsThatCrossBranchesOrFunctionBoundaries() {
    val parser = DuckyScriptParser()
    val invalid = listOf(
      "IF TRUE THEN\nBUTTON_DEF\nELSE\nEND_BUTTON\nEND_IF",
      "TRY\nBUTTON_DEF\nCATCH\nEND_BUTTON\nEND_TRY",
      "FUNCTION test()\nBUTTON_DEF\nEND_FUNCTION\nEND_BUTTON",
      "BUTTON_DEF\nWHILE TRUE\nEND_BUTTON\nEND_WHILE",
    )
    for (script in invalid) {
      val error = assertThrows(IllegalArgumentException::class.java) { parser.parse(script) }
      assertEquals(true, error.message?.contains("Line 3:") == true)
    }
    assertEquals(6, parser.parse("IF TRUE THEN\nBUTTON_DEF\nIF TRUE THEN\nEND_IF\nEND_BUTTON\nEND_IF").size)
  }

  @Test
  fun expandsDefinesUsingHak5LabelBoundaries() {
    val commands = DuckyScriptParser().parse(
      """
        DEFINE WAIT 100
        DEFINE #PART  example
        DEFINE #NESTED #PART
        VAR ${'$'}WAIT = 30
        DELAY ${'$'}WAIT
        DELAY WAIT
        STRING WAITING WAIT xWAIT (WAIT) prefix#PART
        STRING #NESTED
      """.trimIndent(),
    )
    assertEquals(listOf("\$WAIT", "30"), commands[0].args)
    assertEquals(listOf("\$WAIT"), commands[1].args)
    assertEquals(listOf("100"), commands[2].args)
    assertEquals(listOf("WAITING 100 xWAIT (WAIT) prefix example"), commands[3].args)
    assertEquals(listOf("#PART"), commands[4].args)
  }

  @Test
  fun expandsDefinesPerLineInsideMultilineText() {
    val commands = DuckyScriptParser().parse(
      "DEFINE #END END_STRINGLN\nDEFINE TEXT hello\n" +
        "STRINGLN\n  TEXT \n#END\n  \\END_STRINGLN \nEND_STRINGLN\n" +
        "STRING\nTEXT\nworld\nEND_STRING",
    )
    assertEquals(listOf("  hello \nEND_STRINGLN\n  END_STRINGLN "), commands[0].args)
    assertEquals(listOf("helloworld"), commands[1].args)
  }

  @Test
  fun commentBlocksDoNotEmitCommands() {
    val commands = DuckyScriptParser().parse(
      "DEFINE REM_BLOCK ENTER\nREM_BLOCK\nSTRING ignored\nENTER\n  end_rem\nSTRING kept"
    )
    assertEquals(listOf(DuckyCommand(CommandType.STRING, listOf("kept"), 6)), commands)
  }

  @Test
  fun textOperandsRetainLiteralWhitespace() {
    val commands = DuckyScriptParser().parse(
      "  STRING  a  b \nSTRINGLN c\td  \nSTRING_DELAY  20  e\t f "
    )
    assertEquals(listOf(" a  b "), commands[0].args)
    assertEquals(listOf("c\td  "), commands[1].args)
    assertEquals(listOf("20", " e\t f "), commands[2].args)
  }

  @Test
  fun stringBlocksUseTrimmedDelimitersAndKeepLiteralContent() {
    val commands = DuckyScriptParser().parse(
      "STRINGLN\nfirst\n\n  \\END_STRINGLN \n  end_stringln\n" +
        "STRING\nsecond\n third \n end_string"
    )
    assertEquals(
      listOf(
        DuckyCommand(CommandType.STRINGLN, listOf("first\n\n  END_STRINGLN "), 1),
        DuckyCommand(CommandType.STRING, listOf("second third "), 6),
      ),
      commands,
    )
  }

  @Test
  fun emptyStringLnBlockDoesNotAppendAnEnter() {
    assertEquals(emptyList<DuckyCommand>(), DuckyScriptParser().parse("STRINGLN\nEND_STRINGLN"))
  }

  @Test
  fun unterminatedBlockRejectsTheWholeScript() {
    for ((start, end) in listOf("REM_BLOCK" to "END_REM", "STRING" to "END_STRING", "STRINGLN" to "END_STRINGLN")) {
      val error = assertThrows(IllegalArgumentException::class.java) {
        DuckyScriptParser().parse("STRING first\n$start\nSTRING next")
      }
      assertEquals("Line 2: missing $end", error.message)
    }
  }

  @Test
  fun commandNormalizationMatchesUnderscoredNames() {
    val commands = DuckyScriptParser().parse("INJECT_MOD SHIFT\nMEDIA_MUTE\nNUMPAD_1\nreturn 42")
    assertEquals(
      listOf(CommandType.INJECT_MOD, CommandType.MEDIA_MUTE, CommandType.NUMPAD_1, CommandType.RETURN),
      commands.map { it.type },
    )
    assertEquals(listOf("42"), commands.last().args)
  }

  @Test
  fun repeatBudgetAppliesAcrossTheScriptBeforePreprocessing() {
    val parser = DuckyScriptParser()
    val exact = parser.parse("STRING sample\nREPEAT 12000\nREPEAT 8000")
    assertEquals(listOf("8000"), exact.last().args)
    val cumulative = assertThrows(IllegalArgumentException::class.java) {
      parser.parse("STRING sample\nREPEAT 12000\nREPEAT 8001")
    }
    assertEquals("Line 3: REPEAT exceeds the script limit of 20000 repetitions", cumulative.message)
    for (count in listOf("0", "2147483647", "2147483648")) {
      assertThrows(IllegalArgumentException::class.java) {
        parser.parse("STRING sample\nREPEAT $count")
      }
    }
  }

  @Test
  fun rejectsUnknownCommandsInsteadOfTypingTheirLastToken() {
    val parser = DuckyScriptParser()
    for (script in listOf("FOOBAR 1", "//no-space ENTER", "KEY A", "CLICK LEFT")) {
      val error = assertThrows(IllegalArgumentException::class.java) { parser.parse(script) }
      assertTrue(script, error.message?.contains("unsupported command") == true)
    }
  }

  @Test
  fun keepsLegacyKeyCombinations() {
    val commands = DuckyScriptParser().parse("CTRL ALT DEL\nGUI r\nCTRL-ALT-T\nSHIFT")
    assertEquals(4, commands.size)
    assertEquals(
      listOf(
        CommandType.MODIFIER_COMBO,
        CommandType.MODIFIER_COMBO,
        CommandType.MODIFIER_COMBO,
        CommandType.MODIFIER_COMBO,
      ),
      commands.map { it.type },
    )
  }

  @Test
  fun parsesOneWordElseIf() {
    val commands = DuckyScriptParser().parse(
      "IF 1\nSTRING A\nELSE_IF 1\nSTRING B\nELSE\nSTRING C\nEND_IF",
    )
    assertEquals(
      listOf(
        CommandType.IF,
        CommandType.STRING,
        CommandType.ELSE_IF,
        CommandType.STRING,
        CommandType.ELSE,
        CommandType.STRING,
        CommandType.END_IF,
      ),
      commands.map { it.type },
    )
  }

  @Test
  fun parsesCallAndCallFunctionKeywords() {
    val commands = DuckyScriptParser().parse(
      "FUNCTION F()\nRETURN 1\nEND_FUNCTION\nCALL F()\nCALL_FUNCTION F\nF()",
    )
    val calls = commands.filter { it.type == CommandType.CALL_FUNCTION }
    assertEquals(listOf("F", "F", "F"), calls.map { it.args.first() })
  }

  @Test
  fun rejectsUndeclaredFunctionCalls() {
    for (script in listOf("MISSING()", "CALL MISSING", "CALL_FUNCTION MISSING()")) {
      val error = assertThrows(DuckyExpressionSyntaxException::class.java) {
        DuckyScriptParser().parse(script)
      }
      assertTrue(script, error.message?.contains("not declared") == true)
    }
  }

  @Test
  fun rejectsUnbalancedControlFlowBlocks() {
    val cases = mapOf(
      "IF 1\nSTRING A" to "missing END_IF",
      "WHILE 1\nSTRING A" to "missing END_WHILE",
      "FUNCTION F()\nSTRING A" to "missing END_FUNCTION",
      "TRY\nSTRING A" to "missing END_TRY",
      "END_IF" to "unexpected",
      "IF 1\nELSE\nELSE\nEND_IF" to "ELSE",
    )
    for ((script, message) in cases) {
      val error = assertThrows(IllegalArgumentException::class.java) {
        DuckyScriptParser().parse(script)
      }
      assertTrue(script, error.message?.contains(message) == true)
    }
  }

  @Test
  fun repeatExpansionHandlesButtonBodiesAndErrorsWithoutTarget() {
    val button = listOf(
      DuckyCommand(CommandType.BUTTON_DEF, emptyList(), 1),
      DuckyCommand(CommandType.STRING, listOf("A"), 2),
      DuckyCommand(CommandType.REPEAT, listOf("2"), 3),
      DuckyCommand(CommandType.END_BUTTON, emptyList(), 4),
    )
    val expanded = expandRepeatCommands(button)
    assertEquals(5, expanded.size)
    assertEquals(CommandType.STRING, expanded[1].type)
    assertEquals(CommandType.STRING, expanded[2].type)
    assertEquals(CommandType.STRING, expanded[3].type)
    assertEquals(CommandType.END_BUTTON, expanded[4].type)

    val error = assertThrows(IllegalArgumentException::class.java) {
      expandRepeatCommands(listOf(DuckyCommand(CommandType.REPEAT, listOf("2"), 1)))
    }
    assertEquals(true, error.message?.contains("no previous command") == true)
  }

  @Test
  fun optionIsAnAltModifier() {
    assertEquals(HidSpec.MOD_LEFT_ALT, HidSpec.modifierFor("OPTION"))
    assertEquals(HidSpec.MOD_LEFT_ALT, HidSpec.modifierFor(" option "))
  }

  @Test
  fun lineCommentsRequireASpaceAfterSlashes() {
    assertEquals(1, DuckyScriptParser().parse("// comment\nSTRING A").size)
    assertThrows(IllegalArgumentException::class.java) {
      DuckyScriptParser().parse("//no-space")
    }
  }

  @Test
  fun definedGuardsIncludeOnlyTheMatchingBranch() {
    val script = """
      DEFINE #FLAG TRUE
      IF_DEFINED_TRUE #FLAG
      STRING yes
      ELSE_DEFINED
      STRING no
      END_IF_DEFINED
      IF_NOT_DEFINED_TRUE #MISSING
      STRING inverse
      END_IF_DEFINED
      IF_DEFINED_TRUE #MISSING
      STRING absent
      END_IF_DEFINED
    """.trimIndent()
    val commands = DuckyScriptParser().parse(script)
    assertEquals(listOf("yes", "inverse"), commands.map { it.args.first() })
  }

  @Test
  fun definedGuardTruthinessMatchesDuckyScriptRules() {
    val script = """
      DEFINE #DEC 2
      DEFINE #HEX 0x10
      DEFINE #ZERO 0
      DEFINE #WORD hello
      IF_DEFINED_TRUE #DEC
      STRING dec
      END_IF_DEFINED
      IF_DEFINED_TRUE #HEX
      STRING hex
      END_IF_DEFINED
      IF_DEFINED_TRUE #ZERO
      STRING zero
      END_IF_DEFINED
      IF_DEFINED_TRUE #WORD
      STRING word
      END_IF_DEFINED
    """.trimIndent()
    val commands = DuckyScriptParser().parse(script)
    assertEquals(listOf("dec", "hex"), commands.map { it.args.first() })
  }

  @Test
  fun definedGuardsNestAndHideUnknownCommands() {
    val script = """
      DEFINE #OUTER FALSE
      IF_DEFINED_TRUE #OUTER
      GLOBE a
      IF_DEFINED_TRUE #INNER
      STRING nested
      END_IF_DEFINED
      ELSE_DEFINED
      IF_NOT_DEFINED_TRUE #INNER
      STRING kept
      END_IF_DEFINED
      END_IF_DEFINED
    """.trimIndent()
    val commands = DuckyScriptParser().parse(script)
    assertEquals(listOf("kept"), commands.map { it.args.first() })
  }

  @Test
  fun definedGuardDirectivesAreLiteralInsideCommentsAndStrings() {
    val script = """
      REM_BLOCK
      IF_DEFINED_TRUE #X
      END_REM
      STRING
      IF_DEFINED_TRUE #X
      END_STRING
      STRINGLN
      END_IF_DEFINED
      END_STRINGLN
    """.trimIndent()
    val commands = DuckyScriptParser().parse(script)
    assertEquals(listOf("IF_DEFINED_TRUE #X"), commands[0].args)
    assertEquals(listOf("END_IF_DEFINED"), commands[1].args)
  }

  @Test
  fun definedGuardsExcludeWholeCommentAndStringBlocks() {
    val script = """
      DEFINE #OFF FALSE
      IF_DEFINED_TRUE #OFF
      REM_BLOCK
      STRING hidden
      END_REM
      STRING
      hidden text
      END_STRING
      END_IF_DEFINED
      STRING visible
    """.trimIndent()
    val commands = DuckyScriptParser().parse(script)
    assertEquals(listOf("visible"), commands.map { it.args.first() })
  }

  @Test
  fun definedGuardErrorsCarryLineNumbers() {
    val cases = mapOf(
      "IF_DEFINED_TRUE #X\nSTRING A" to "missing END_IF_DEFINED",
      "ELSE_DEFINED" to "ELSE_DEFINED without",
      "END_IF_DEFINED" to "END_IF_DEFINED without",
    )
    for ((script, message) in cases) {
      val error = assertThrows(IllegalArgumentException::class.java) {
        DuckyScriptParser().parse(script)
      }
      assertTrue(script, error.message?.contains(message) == true)
    }
  }

  @Test
  fun inlineRepeatCopiesItsCommandAndNests() {
    val direct = DuckyScriptParser().parse("REPEAT 3 ENTER")
    assertEquals(
      listOf(CommandType.ENTER, CommandType.ENTER, CommandType.ENTER),
      direct.map { it.type },
    )
    assertEquals(listOf(1, 1, 1), direct.map { it.lineNumber })

    val nested = DuckyScriptParser().parse("REPEAT 2 REPEAT 2 STRING hi")
    assertEquals(List(4) { "hi" }, nested.map { it.args.first() })

    val single = DuckyScriptParser().parse("REPEAT 1 DELAY 10")
    assertEquals(listOf(CommandType.DELAY), single.map { it.type })
  }

  @Test
  fun inlineRepeatIsLiteralInsideStringBlocks() {
    val commands = DuckyScriptParser().parse("STRING\nREPEAT 3 ENTER\nEND_STRING")
    assertEquals(listOf("REPEAT 3 ENTER"), commands.single().args)
  }

  @Test
  fun inlineRepeatBudgetIsEnforced() {
    val tooLarge = assertThrows(IllegalArgumentException::class.java) {
      DuckyScriptParser().parse("REPEAT 20001 ENTER")
    }
    assertEquals("Line 1: REPEAT requires a count from 1 to 20000", tooLarge.message)

    val cumulative = assertThrows(IllegalArgumentException::class.java) {
      DuckyScriptParser().parse("REPEAT 12000 ENTER\nREPEAT 8001 DELAY 1")
    }
    assertEquals("Line 2: REPEAT exceeds the script limit of 20000 repetitions", cumulative.message)
  }

  @Test
  fun compilerAndIdeMarkersAreAcceptedAsNoOps() {
    val commands = DuckyScriptParser().parse(
      "STAGE build\nEND_STAGE\nPREPROCESSOR_DISABLED\n" +
        "INJECT_PAYLOAD_LINE_NUMBER 12\nDEBUGGER_BREAKPOINT 4\n" +
        "INJECT_BREAKPOINT_LINE_NUMBER 9\nVERSION 1.2\nSTRING kept",
    )
    assertEquals(listOf(DuckyCommand(CommandType.STRING, listOf("kept"), 8)), commands)
  }

  @Test
  fun embeddedLanguageStringBlocksAndAliases() {
    val script = "STRINGLN_PYTHON\nprint(\"hi\")\nEND_STRINGLN\n" +
      "STRING_BASH\necho hi\nEND_STRING\n" +
      "STRINGLN_HTML\n<b>x</b>\nEND_STRINGLN\n" +
      "STRING_POWERSHELL Write-Host hi"
    val commands = DuckyScriptParser().parse(script)
    assertEquals(
      listOf(
        CommandType.STRINGLN,
        CommandType.STRING,
        CommandType.STRINGLN,
        CommandType.STRING,
      ),
      commands.map { it.type },
    )
    assertEquals("print(\"hi\")", commands[0].args.single())
    assertEquals("echo hi", commands[1].args.single())
    assertEquals("<b>x</b>", commands[2].args.single())
    assertEquals("Write-Host hi", commands[3].args.single())
  }

  @Test
  fun bareStringDelayParsesAsAOneShot() {
    val commands = DuckyScriptParser().parse(
      "STRING_DELAY 20\nDEFAULT_STRING_DELAY 5\nSTRINGLN x",
    )
    assertEquals(
      listOf(CommandType.STRING_DELAY, CommandType.DEFAULT_STRING_DELAY, CommandType.STRINGLN),
      commands.map { it.type },
    )
    assertEquals(listOf("20"), commands[0].args)
    assertEquals(listOf("5"), commands[1].args)
  }

  @Test
  fun parsesRawHidAndMediaCommands() {
    val commands = DuckyScriptParser().parse(
      "KEYCODE 0x0204\nINJECT 0x04\nKEY_DOWN 0x04\nKEY_UP 4\n" +
        "MOD_DOWN 0x02\nMOD_UP 0x02\nMOD_KEY_DOWN 0x02 0x04\nMOD_KEY_UP 0x02 0x04\n" +
        "MEDIA VOLUME_UP\nLEFTCLICK\nRIGHT_CLICK\nMIDDLECLICK\nWHEEL_CLICK\n" +
        "MOUSEMOVE 10 -5\nMOUSESCROLL -3",
    )
    assertEquals(
      listOf(
        CommandType.KEYCODE,
        CommandType.KEYCODE,
        CommandType.RAW_KEY_DOWN,
        CommandType.RAW_KEY_UP,
        CommandType.RAW_MOD_DOWN,
        CommandType.RAW_MOD_UP,
        CommandType.RAW_MOD_KEY_DOWN,
        CommandType.RAW_MOD_KEY_UP,
        CommandType.MEDIA_KEY,
        CommandType.MOUSE_CLICK,
        CommandType.MOUSE_CLICK,
        CommandType.MOUSE_CLICK,
        CommandType.MOUSE_CLICK,
        CommandType.MOUSE_MOVE,
        CommandType.MOUSE_SCROLL,
      ),
      commands.map { it.type },
    )
    assertEquals(listOf("0x0204"), commands[0].args)
    assertEquals(listOf("4"), commands[3].args)
    assertEquals(listOf("0x02", "0x04"), commands[6].args)
    assertEquals(listOf("VOLUME_UP"), commands[8].args)
    assertEquals(listOf("LEFT", "1"), commands[9].args)
    assertEquals(listOf("10", "-5", "1"), commands[13].args)
    assertEquals(listOf("DOWN", "3"), commands[14].args)
    assertEquals(CommandType.KEYDOWN, DuckyScriptParser().parse("KEYDOWN ENTER").single().type)
  }

  @Test
  fun parsesHostAndLanguageCommands() {
    val commands = DuckyScriptParser().parse(
      "GLOBE F5\nSYSRQ r\nALTCHAR 065\nALTSTRING Hello\nALTCODE Hi\n" +
        "DUCKY_LANG de\nEXFIL 42\nEXFIL_DELAY 10\nID 03EB:2402\n" +
        "SAVE_ATTACKMODE\nRESTORE_ATTACKMODE\n" +
        "SAVE_HOST_KEYBOARD_LOCK_STATE\nRESTORE_HOST_KEYBOARD_LOCK_STATE\n" +
        "WAIT_FOR_CAPS_ON\nWAIT_FOR_NUM_CHANGE\nWAIT_FOR_SCROLL_OFF\n" +
        "HIDE_PAYLOAD\nRESTORE_PAYLOAD\nRESTART_PAYLOAD\nRESET\n" +
        "WAIT_FOR_STORAGE_ACTIVITY\nENABLE_SYSTEM_LEDS\nDISABLE_SYSTEM_LEDS\n" +
        "LED_GREEN\nLED_RED",
    )
    assertEquals(
      listOf(
        CommandType.GLOBE,
        CommandType.SYSRQ,
        CommandType.ALTCHAR,
        CommandType.ALTSTRING,
        CommandType.ALTSTRING,
        CommandType.DUCKY_LANG,
        CommandType.EXFIL,
        CommandType.EXFIL_DELAY,
        CommandType.IDENTITY,
        CommandType.SAVE_ATTACKMODE,
        CommandType.RESTORE_ATTACKMODE,
        CommandType.SAVE_LOCK_STATE,
        CommandType.RESTORE_LOCK_STATE,
        CommandType.WAIT_FOR_LOCK_STATE,
        CommandType.WAIT_FOR_LOCK_STATE,
        CommandType.WAIT_FOR_LOCK_STATE,
        CommandType.HIDE_PAYLOAD,
        CommandType.RESTORE_PAYLOAD,
        CommandType.RESTART_PAYLOAD,
        CommandType.RESET_INPUT,
        CommandType.STORAGE_WAIT,
        CommandType.SYSTEM_LEDS,
        CommandType.SYSTEM_LEDS,
        CommandType.LED_G,
        CommandType.LED_R,
      ),
      commands.map { it.type },
    )
    assertEquals(listOf("F5"), commands[0].args)
    assertEquals(listOf("065"), commands[2].args)
    assertEquals(listOf("Hello"), commands[3].args)
    assertEquals(listOf("Hi"), commands[4].args)
    assertEquals(listOf("de"), commands[5].args)
    assertEquals(listOf("42"), commands[6].args)
    assertEquals(listOf("1"), commands[21].args)
    assertEquals(listOf("0"), commands[22].args)
  }

  @Test
  fun extensionBodiesParseAsNormalCode() {
    val commands = DuckyScriptParser().parse(
      """
      EXTENSION THIRD_PARTY
      VERSION 1.0
      DEFINE #GREETING HELLO
      FUNCTION SAY_EXT()
        STRINGLN #GREETING
      END_FUNCTION
      GLOBE a
      END_EXTENSION
      STRING kept
      SAY_EXT()
      """.trimIndent(),
    )
    assertEquals(
      listOf(
        CommandType.FUNCTION, CommandType.STRINGLN, CommandType.END_FUNCTION,
        CommandType.GLOBE, CommandType.STRING, CommandType.CALL_FUNCTION,
      ),
      commands.map { it.type },
    )
    assertEquals(listOf("HELLO"), commands[1].args)
    assertEquals(listOf("kept"), commands[4].args)
  }

  @Test
  fun extensionBlocksMustNestCorrectly() {
    for (script in listOf(
      "EXTENSION ONE\nEXTENSION TWO\nEND_EXTENSION\nEND_EXTENSION",
      "END_EXTENSION",
      "EXTENSION ONE\nSTRING unterminated",
    )) {
      assertThrows(script, IllegalArgumentException::class.java) {
        DuckyScriptParser().parse(script)
      }
    }
  }

  @Test
  fun duckyLanguageCodesMapToBuiltInLayouts() {
    assertEquals(KeyboardLayout.LAYOUT_DE, duckyLanguageLayout("de"))
    assertEquals(KeyboardLayout.LAYOUT_FR, duckyLanguageLayout("fr-FR"))
    assertEquals(KeyboardLayout.LAYOUT_BR, duckyLanguageLayout("pt-br"))
    assertEquals(KeyboardLayout.LAYOUT_US, duckyLanguageLayout("en"))
    assertEquals(KeyboardLayout.LAYOUT_US, duckyLanguageLayout("xx"))
  }

  @Test
  fun lockVariablesAndWaitCommandsAreAccepted() {
    val commands = DuckyScriptParser().parse(
      "IF (\$_CAPSLOCK_ON == TRUE) THEN\nWAIT_FOR_NUM_CHANGE\nEND_IF\n" +
        "SAVE_HOST_KEYBOARD_LOCK_STATE\nDELAY 10\nRESTORE_HOST_KEYBOARD_LOCK_STATE",
    )
    assertEquals(
      listOf(
        CommandType.IF,
        CommandType.WAIT_FOR_LOCK_STATE,
        CommandType.END_IF,
        CommandType.SAVE_LOCK_STATE,
        CommandType.DELAY,
        CommandType.RESTORE_LOCK_STATE,
      ),
      commands.map { it.type },
    )
    assertEquals(listOf("NUMCHANGE"), commands[1].args)
  }

  @Test
  fun textVariableSubstitutionLeavesUnknownAndReturnCodesLiteral() {
    assertEquals("x12", substituteTextVariables("x\$A") { if (it == "\$A") 12 else null })
    assertEquals("\$UNKNOWN", substituteTextVariables("\$UNKNOWN") { null })
    assertEquals("echo \$?", substituteTextVariables("echo \$?") { null })
  }

  @Test
  fun acceptsParenthesizedAndBraceControlFlowClosers() {
    val commands = DuckyScriptParser().parse(
      "IF(1) {\nSTRING A\n}\nWHILE (1)\nDELAY 1\nEND_WHILE()",
    )
    assertEquals(
      listOf(
        CommandType.IF,
        CommandType.STRING,
        CommandType.END_IF,
        CommandType.WHILE,
        CommandType.DELAY,
        CommandType.END_WHILE,
      ),
      commands.map { it.type },
    )
  }

  @Test
  fun acceptsEitherStringCloserAndStrayClosers() {
    val block = DuckyScriptParser().parse("STRING\nhello\nEND_STRINGLN")
    assertEquals(listOf(DuckyCommand(CommandType.STRING, listOf("hello"), 1)), block)
    val lineBlock = DuckyScriptParser().parse("STRINGLN\nworld\nEND_STRING")
    assertEquals(listOf(DuckyCommand(CommandType.STRINGLN, listOf("world"), 1)), lineBlock)
    val single = DuckyScriptParser().parse(
      "STRING hello END_STRING\nSTRINGLN world END_STRINGLN",
    )
    assertEquals(listOf("hello", "world"), single.map { it.args.single() })
    val stray = DuckyScriptParser().parse(
      "END_STRING\nEND_STRINGLN\nEND_REM\nEND_REM note\nSTRING A",
    )
    assertEquals(listOf(DuckyCommand(CommandType.STRING, listOf("A"), 5)), stray)
  }

  @Test
  fun legacyDuckyScriptOnePayloadStillParses() {
    val commands = DuckyScriptParser().parse(
      "REM DuckyScript 1.0 sample\n" +
        "DELAY 500\n" +
        "GUI r\n" +
        "DELAY 500\n" +
        "STRING notepad\n" +
        "ENTER\n" +
        "DELAY 500\n" +
        "STRING Hello, world! 123\n" +
        "CTRL S\n" +
        "ALT F4\n" +
        "REPEAT 2",
    )
    assertEquals(
      listOf(
        CommandType.DELAY,
        CommandType.MODIFIER_COMBO,
        CommandType.DELAY,
        CommandType.STRING,
        CommandType.ENTER,
        CommandType.DELAY,
        CommandType.STRING,
        CommandType.MODIFIER_COMBO,
        CommandType.MODIFIER_COMBO,
        CommandType.REPEAT,
      ),
      commands.map { it.type },
    )
    assertEquals(listOf("notepad"), commands[3].args)
    assertEquals(listOf("Hello, world! 123"), commands[6].args)
    assertEquals(listOf("2"), commands.last().args)
  }

  @Test
  fun storageWaitCommandsKeepTheirDirection() {
    val commands = DuckyScriptParser().parse(
      "WAIT_FOR_STORAGE_ACTIVITY\nWAIT_FOR_STORAGE_INACTIVITY",
    )
    assertEquals(
      listOf(CommandType.STORAGE_WAIT, CommandType.STORAGE_WAIT),
      commands.map { it.type },
    )
    assertEquals(listOf("activity"), commands[0].args)
    assertEquals(listOf("inactivity"), commands[1].args)
  }
}
