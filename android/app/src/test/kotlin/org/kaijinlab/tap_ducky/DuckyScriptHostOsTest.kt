package org.kaijinlab.tap_ducky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DuckyScriptHostOsTest {
  @Test
  fun matchesDuckyScriptMk2NumericOsValues() {
    val names = listOf("UNKNOWN", "WINDOWS", "MACOS", "LINUX", "ANDROID", "IOS", "CHROMEOS")
    for ((value, name) in names.withIndex()) {
      assertEquals(value, DuckyScriptHostOs.constant(name))
      assertEquals(value, DuckyScriptHostOs.encode(name))
    }
    assertEquals(0, DuckyScriptHostOs.encode(null))
    assertEquals(0, DuckyScriptHostOs.encode("unrecognized"))
  }

  @Test
  fun rejectsMisspelledConstantsInsteadOfTreatingThemAsUnknownOs() {
    val script = "REM sample\nIF (\$_OS == WINDWOS) THEN\nDELAY 20\nEND_IF"
    val error = assertThrows(DuckyExpressionSyntaxException::class.java) {
      DuckyScriptParser().parse(script)
    }
    assertEquals(2, error.lineNumber)
    assertEquals("Unknown constant 'WINDWOS'", error.message)
    assertEquals(1, ExpressionEvaluator().evaluate("\$_OS == UNKNOWN", emptyMap()))
  }

  @Test
  fun comparesTheCurrentFingerprintWithHak5Names() {
    var host: String? = null
    val evaluator = ExpressionEvaluator {
      if (it == DuckyScriptHostOs.variable) DuckyScriptHostOs.encode(host) else null
    }
    val os = DuckyScriptHostOs.variable
    assertEquals(1, evaluator.evaluate("$os == UNKNOWN", emptyMap()))

    for (name in listOf("windows", "macos", "linux", "chromeos", "android", "ios")) {
      host = name
      assertEquals(1, evaluator.evaluate("$os == ${name.uppercase()}", emptyMap()))
      assertEquals(0, evaluator.evaluate("$os == UNKNOWN", emptyMap()))
    }
    host = null
    assertEquals(0, evaluator.evaluate("$os == IOS", emptyMap()))
  }

  @Test
  fun adaptsImportedOsExtensionAndPreservesDelayExpressions() {
    val parser = DuckyScriptParser()
    val script = """
      EXTENSION OS_DETECTION
      FUNCTION DETECT_OS()
        ${DuckyScriptHostOs.variable} = WINDOWS
      END_FUNCTION
      END_EXTENSION
      DETECT_OS()
      IF (${DuckyScriptHostOs.variable} == MACOS) THEN
        DELAY ${'$'}pause + 30
      END_IF
    """.trimIndent()
    val commands = parser.parse(script)
    assertEquals(
      listOf(
        CommandType.FUNCTION, CommandType.VAR, CommandType.END_FUNCTION,
        CommandType.DETECT_OS, CommandType.IF, CommandType.DELAY, CommandType.END_IF,
      ),
      commands.map { it.type },
    )
    assertEquals(listOf(DuckyScriptHostOs.variable, "WINDOWS"), commands[1].args)
    assertEquals(2, commands.first().lineNumber)
    val delay = commands[5].args.single()
    assertEquals(50, ExpressionEvaluator().evaluate(delay, mapOf("\$pause" to 20)))
  }

  @Test
  fun reportsInvalidCallsAndWritesBeforeExecution() {
    val parser = DuckyScriptParser()
    for (script in listOf(
      "DETECT_OS(1)",
      "FUNCTION sample(${DuckyScriptHostOs.variable})\nEND_FUNCTION",
      "EXTENSION OS_DETECTION\nREM Missing terminator",
    )) {
      assertThrows(script, IllegalArgumentException::class.java) { parser.parse(script) }
    }
  }
}
