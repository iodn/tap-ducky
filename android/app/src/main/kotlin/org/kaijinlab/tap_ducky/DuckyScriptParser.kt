package org.kaijinlab.tap_ducky

import java.util.Locale
import java.util.Calendar
import java.util.regex.Pattern
import kotlin.random.Random

internal const val MAX_SCRIPT_REPEATS = 20_000
private const val MAX_DEFINED_GUARDS = 64
private const val MAX_REPEAT_EXPANSION_PASSES = 32
private const val MAX_PAYLOAD_RESTARTS = 1000
private const val GLOBE_CONSUMER_USAGE = 0x29D

data class DuckyCommand(
  val type: CommandType,
  val args: List<String> = emptyList(),
  val lineNumber: Int = 0
)

enum class CommandType {
  REM,
  REM_BLOCK_START,
  REM_BLOCK_END,
  STRING,
  STRINGLN,
  STRING_DELAY,
  DEFAULT_STRING_DELAY,
  STRING_BLOCK_START,
  STRING_BLOCK_END,
  STRINGLN_BLOCK_START,
  STRINGLN_BLOCK_END,
  DELAY,
  DEFAULTDELAY,
  DEFAULT_DELAY,
  KEY,
  KEYDOWN,
  KEYUP,
  KEYCODE,
  RAW_KEY_DOWN,
  RAW_KEY_UP,
  RAW_MOD_DOWN,
  RAW_MOD_UP,
  RAW_MOD_KEY_DOWN,
  RAW_MOD_KEY_UP,
  MEDIA_KEY,
  GLOBE,
  SYSRQ,
  ALTCHAR,
  ALTSTRING,
  DUCKY_LANG,
  EXFIL,
  EXFIL_DELAY,
  IDENTITY,
  SAVE_ATTACKMODE,
  RESTORE_ATTACKMODE,
  SAVE_LOCK_STATE,
  RESTORE_LOCK_STATE,
  WAIT_FOR_LOCK_STATE,
  HIDE_PAYLOAD,
  RESTORE_PAYLOAD,
  RESTART_PAYLOAD,
  RESET_INPUT,
  SYSTEM_LEDS,
  STORAGE_WAIT,
  HOLD,
  RELEASE,
  INJECT_MOD,
  INJECT_VAR,
  REPEAT,
  MODIFIER_COMBO,
  MOUSE_CLICK,
  MOUSE_HOLD,
  MOUSE_DRAG,
  MOUSE_MOVE,
  MOUSE_SCROLL,
  IF,
  ELSE_IF,
  ELSE,
  END_IF,
  WHILE,
  END_WHILE,
  TRY,
  CATCH,
  END_TRY,
  SLEEP_UNTIL,
  WAIT_FOR,
  WAIT_FOR_BUTTON_PRESS,
  ENABLE_BUTTON,
  DISABLE_BUTTON,
  BUTTON_DEF,
  END_BUTTON,
  STOP_PAYLOAD,
  LED_OFF,
  LED_R,
  LED_G,
  FUNCTION,
  END_FUNCTION,
  RETURN,
  CALL_FUNCTION,
  DETECT_OS,
  MENU,
  APP,
  ENTER,
  ESCAPE,
  ESC,
  BACKSPACE,
  TAB,
  SPACE,
  CAPSLOCK,
  NUMLOCK,
  SCROLLLOCK,
  PRINTSCREEN,
  PAUSE,
  BREAK,
  INSERT,
  HOME,
  PAGEUP,
  PAGEDOWN,
  DELETE,
  END,
  UP,
  DOWN,
  LEFT,
  RIGHT,
  F1,
  F2,
  F3,
  F4,
  F5,
  F6,
  F7,
  F8,
  F9,
  F10,
  F11,
  F12,
  F13,
  F14,
  F15,
  F16,
  F17,
  F18,
  F19,
  F20,
  F21,
  F22,
  F23,
  F24,
  DEFINE,
  VAR,
  ATTACKMODE,
  RANDOM_LOWERCASE_LETTER,
  RANDOM_UPPERCASE_LETTER,
  RANDOM_LETTER,
  RANDOM_NUMBER,
  RANDOM_SPECIAL,
  RANDOM_CHAR,
  MEDIA_PLAYPAUSE,
  MEDIA_STOP,
  MEDIA_PREV,
  MEDIA_NEXT,
  MEDIA_VOLUMEUP,
  MEDIA_VOLUMEDOWN,
  MEDIA_MUTE,
  NUMPAD_0,
  NUMPAD_1,
  NUMPAD_2,
  NUMPAD_3,
  NUMPAD_4,
  NUMPAD_5,
  NUMPAD_6,
  NUMPAD_7,
  NUMPAD_8,
  NUMPAD_9,
  NUMPAD_PLUS,
  NUMPAD_MINUS,
  NUMPAD_MULTIPLY,
  NUMPAD_DIVIDE,
  NUMPAD_ENTER,
  NUMPAD_PERIOD,
  UNKNOWN
}

/**
 * Expand legacy `REPEAT <n>` commands (repeat the previous command) inside a
 * flat command list. BUTTON_DEF bodies are expanded against their own body so
 * a REPEAT inside a handler targets the handler's previous command. Function
 * bodies are passed here separately by the executor/estimator.
 */
internal fun expandRepeatCommands(commands: List<DuckyCommand>): List<DuckyCommand> {
  val result = mutableListOf<DuckyCommand>()
  var lastAdded: DuckyCommand? = null
  var i = 0
  while (i < commands.size) {
    val cmd = commands[i]
    if (cmd.type == CommandType.BUTTON_DEF) {
      result.add(cmd)
      val body = mutableListOf<DuckyCommand>()
      i++
      while (i < commands.size && commands[i].type != CommandType.END_BUTTON) {
        body.add(commands[i])
        i++
      }
      require(i < commands.size) { "Line ${cmd.lineNumber}: missing END_BUTTON" }
      result.addAll(expandRepeatCommands(body))
      result.add(commands[i]) // END_BUTTON
      i++
      lastAdded = null
      continue
    }
    when (cmd.type) {
      CommandType.REPEAT -> {
        val target = lastAdded
          ?: throw IllegalArgumentException("Line ${cmd.lineNumber}: REPEAT has no previous command")
        val count = cmd.args.single().toInt()
        repeat(count) { result.add(target) }
      }

      else -> {
        result.add(cmd)
        lastAdded = cmd
      }
    }
    i++
  }
  return result
}

private val EMBEDDED_STRING_LANGUAGES = setOf(
  "POWERSHELL",
  "BASH",
  "BATCH",
  "JAVASCRIPT",
  "PYTHON",
  "RUBY",
  "HTML",
)

/**
 * DuckyScript 3.0 embedded-language string containers are pure aliases of
 * STRING/STRINGLN; the language name only documents the pasted text. The
 * keyword is the raw first token (underscores preserved).
 */
internal fun embeddedStringType(keyword: String): CommandType? {
  val k = keyword.uppercase(Locale.US)
  if (k == "STRING") return CommandType.STRING
  if (k == "STRINGLN") return CommandType.STRINGLN
  val separator = k.indexOf('_')
  if (separator <= 0) return null
  if (k.substring(separator + 1) !in EMBEDDED_STRING_LANGUAGES) return null
  return when (k.substring(0, separator)) {
    "STRING" -> CommandType.STRING
    "STRINGLN" -> CommandType.STRINGLN
    else -> null
  }
}

/**
 * DuckyScript 3.0 substitutes `$NAME` inside STRING text at runtime. Unknown
 * names stay literal; `$?` is deliberately not substituted here so DuckyScript
 * 1.0 shell snippets such as `STRING echo $?` keep typing literally.
 * Inserted digits are not rescanned.
 */
private val TEXT_VARIABLE_PATTERN = Regex("\\$[A-Za-z0-9_]+")

internal fun substituteTextVariables(text: String, resolve: (String) -> Int?): String {
  if (!text.contains('$')) return text
  return TEXT_VARIABLE_PATTERN.replace(text) { match ->
    resolve(match.value)?.toString() ?: match.value
  }
}

/**
 * Map a DuckyScript DUCKY_LANG code onto one of TapDucky's built-in layouts.
 * Unknown codes fall back to US, matching DuckyScript's en-US reset behavior.
 */
internal fun duckyLanguageLayout(code: String): Int = when (code.trim().lowercase(Locale.US)) {
  "en", "en-us", "us" -> KeyboardLayout.LAYOUT_US
  "de", "de-de" -> KeyboardLayout.LAYOUT_DE
  "fr", "fr-fr" -> KeyboardLayout.LAYOUT_FR
  "es", "es-es" -> KeyboardLayout.LAYOUT_ES
  "it", "it-it" -> KeyboardLayout.LAYOUT_IT
  "pt", "pt-pt" -> KeyboardLayout.LAYOUT_PT
  "sv", "sv-se" -> KeyboardLayout.LAYOUT_SV
  "no", "nb", "nb-no" -> KeyboardLayout.LAYOUT_NO
  "da", "dk", "da-dk" -> KeyboardLayout.LAYOUT_DK
  "fi", "fi-fi" -> KeyboardLayout.LAYOUT_FI
  "ru", "ru-ru" -> KeyboardLayout.LAYOUT_RU
  "tr", "tr-tr" -> KeyboardLayout.LAYOUT_TR
  "si", "sl" -> KeyboardLayout.LAYOUT_SI
  "hr" -> KeyboardLayout.LAYOUT_HR
  "gb", "en-gb", "uk" -> KeyboardLayout.LAYOUT_GB
  "ca", "fr-ca" -> KeyboardLayout.LAYOUT_CA
  "br", "pt-br" -> KeyboardLayout.LAYOUT_BR
  "be", "nl-be" -> KeyboardLayout.LAYOUT_BE
  "hu" -> KeyboardLayout.LAYOUT_HU
  else -> KeyboardLayout.LAYOUT_US
}

class DuckyScriptParser {
  internal var readsButtonPress = false
    private set

  private val defines = mutableMapOf<String, String>()
  private var definePattern: Regex? = null
  private val defineDeclaration = Regex("^DEFINE\\s+(\\S+)\\s(.*)$", RegexOption.IGNORE_CASE)
  private val modifierCommands = setOf(
    "GUI",
    "WINDOWS",
    "COMMAND",
    "SHIFT",
    "ALT",
    "CONTROL",
    "CTRL",
    "OPTION"
  )

  private val functionCallRegex = Regex("^([A-Za-z_][A-Za-z0-9_]*)\\s*\\((.*)\\)\\s*$")
  private val variableName = "\\$(?:[A-Za-z0-9_]+|\\?)"
  private val assignRegex = Regex("^($variableName)\\s*=\\s*(.*)$")
  private val varDeclRegex = Regex("^VAR\\s+($variableName)(?:\\s*=\\s*(.*)|\\s+(.+))?$", RegexOption.IGNORE_CASE)

  fun parse(script: String): List<DuckyCommand> {
    readsButtonPress = false
    defines.clear()
    definePattern = null
    val commands = mutableListOf<DuckyCommand>()
    val lines = preprocessSource(script.lines())
    var inRemBlock = false
    var inExtension = false
    var stringBlockType: CommandType? = null
    val stringBlockLines = mutableListOf<String>()
    var blockStart = 0
    var remainingRepeats = MAX_SCRIPT_REPEATS
    var lineNumber = 0

    for ((sourceLine, raw) in lines) {
      lineNumber = sourceLine
      val trimmed = raw.trim()

      if (inRemBlock) {
        if (trimmed.equals("END_REM", ignoreCase = true)) {
          inRemBlock = false
        }
        continue
      }

      val blockType = stringBlockType
      if (blockType != null) {
        // DuckyScript accepts either string closer for both block forms.
        if (trimmed.equals("END_STRING", ignoreCase = true) ||
          trimmed.equals("END_STRINGLN", ignoreCase = true)
        ) {
          if (stringBlockLines.isNotEmpty()) {
            val separator = if (blockType == CommandType.STRINGLN) "\n" else ""
            commands.add(DuckyCommand(blockType, listOf(stringBlockLines.joinToString(separator)), blockStart))
          }
          stringBlockType = null
          stringBlockLines.clear()
        } else {
          val escapedCloser = trimmed.startsWith("\\") &&
            (trimmed.substring(1).equals("END_STRING", ignoreCase = true) ||
              trimmed.substring(1).equals("END_STRINGLN", ignoreCase = true))
          val text = if (escapedCloser) raw.replaceFirst("\\", "") else raw
          stringBlockLines.add(expandDefines(text))
        }
        continue
      }

      if (trimmed.isEmpty()) continue
      // Payload Studio / DuckyScript 3.0 line comments require a space after
      // the slashes; "//text" is not a comment.
      if (trimmed.length >= 3 && trimmed[0] == '/' && trimmed[1] == '/' && trimmed[2] == ' ') continue
      val sourceKeyword = trimmed.takeWhile { !it.isWhitespace() }
      when (sourceKeyword.uppercase(Locale.US)) {
        "REM", "END_STRING", "END_STRINGLN", "END_REM" -> continue
        "DEFINE" -> {
          defineDeclaration.matchEntire(raw.trimStart())?.let { declaration ->
            defines[declaration.groupValues[1]] = declaration.groupValues[2]
            definePattern = null
          }
          continue
        }
        "REM_BLOCK" -> {
          inRemBlock = true
          blockStart = lineNumber
          continue
        }
        "EXTENSION" -> {
          // Extension bodies are regular code: DEFINEs and IF_DEFINED guards
          // inside them are resolved by preprocessSource, functions they
          // declare can be called later, and top-level lines run in place.
          require(!inExtension) { "Line $lineNumber: nested EXTENSION" }
          inExtension = true
          blockStart = lineNumber
          continue
        }
        "END_EXTENSION" -> {
          require(inExtension) { "Line $lineNumber: END_EXTENSION without EXTENSION" }
          inExtension = false
          continue
        }
      }

      val expanded = expandDefines(raw.trimStart())
      val line = expanded.trimEnd()

      val assignMatch = assignRegex.matchEntire(line)
      if (assignMatch != null) {
        val varName = assignMatch.groupValues[1].trim()
        val expr = assignMatch.groupValues[2].trim()
        if (expr.isEmpty()) variableSyntaxError(lineNumber, "Expected a value after '='")
        requireWritableVariable(varName, lineNumber)
        commands.add(DuckyCommand(CommandType.VAR, listOf(varName, expr), lineNumber))
        continue
      }

      val parseLine = if (
        line.startsWith("IF(", ignoreCase = true) || line.startsWith("WHILE(", ignoreCase = true)
      ) {
        line.replaceFirst(Regex("^(IF|WHILE)\\(", RegexOption.IGNORE_CASE), "$1 (")
      } else {
        line
      }
      val parts = parseLine.split(Pattern.compile("\\s+"))
      if (parts.isEmpty()) continue
      val cmdRaw = parts[0].uppercase(Locale.US)
      val cmd = cmdRaw.replace("_", "")

      val embeddedType = embeddedStringType(cmdRaw)
      if (embeddedType != null) {
        val text = expanded.drop(parts[0].length + 1)
        if (text.isBlank()) {
          stringBlockType = embeddedType
          blockStart = lineNumber
        } else {
          commands.add(DuckyCommand(embeddedType, listOf(stripTrailingStringCloser(text)), lineNumber))
        }
        continue
      }

      when (cmd) {
        "REM" -> continue
        // Compiler and IDE markers are metadata. Payload Studio emits them,
        // so accept them as no-ops instead of failing the whole payload.
        "STAGE", "ENDSTAGE", "PREPROCESSORDISABLED", "INJECTPAYLOADLINENUMBER",
        "DEBUGGERBREAKPOINT", "INJECTBREAKPOINTLINENUMBER", "VERSION" -> continue
        "REMBLOCK" -> {
          inRemBlock = true
          blockStart = lineNumber
        }
        "TRY" -> {
          commands.add(DuckyCommand(CommandType.TRY, emptyList(), lineNumber))
        }
        "CATCH" -> {
          commands.add(DuckyCommand(CommandType.CATCH, emptyList(), lineNumber))
        }
        "ENDTRY" -> {
          commands.add(DuckyCommand(CommandType.END_TRY, emptyList(), lineNumber))
        }
        "SLEEPUNTIL" -> {
          val arg = parts.drop(1).joinToString(" ").trim()
          commands.add(DuckyCommand(CommandType.SLEEP_UNTIL, listOf(arg), lineNumber))
        }
        "WAITFOR" -> {
          val args = parts.drop(1)
          commands.add(DuckyCommand(CommandType.WAIT_FOR, args, lineNumber))
        }
        "WAITFORBUTTONPRESS" -> {
          require(parts.size == 1) { "Line $lineNumber: WAIT_FOR_BUTTON_PRESS takes no arguments" }
          commands.add(DuckyCommand(CommandType.WAIT_FOR_BUTTON_PRESS, emptyList(), lineNumber))
        }
        "ENABLEBUTTON", "DISABLEBUTTON" -> {
          val type = if (cmd == "ENABLEBUTTON") CommandType.ENABLE_BUTTON else CommandType.DISABLE_BUTTON
          require(parts.size == 1) { "Line $lineNumber: ${type.name} takes no arguments" }
          commands.add(DuckyCommand(type, emptyList(), lineNumber))
        }
        "BUTTONDEF", "ENDBUTTON" -> {
          val type = if (cmd == "BUTTONDEF") CommandType.BUTTON_DEF else CommandType.END_BUTTON
          require(parts.size == 1) { "Line $lineNumber: ${type.name} takes no arguments" }
          commands.add(DuckyCommand(type, emptyList(), lineNumber))
        }
        "STOPPAYLOAD" -> {
          require(parts.size == 1) { "Line $lineNumber: STOP_PAYLOAD takes no arguments" }
          commands.add(DuckyCommand(CommandType.STOP_PAYLOAD, emptyList(), lineNumber))
        }
        "LEDOFF", "LEDR", "LEDG", "LEDRED", "LEDGREEN" -> {
          val type = when (cmd) {
            "LEDR", "LEDRED" -> CommandType.LED_R
            "LEDG", "LEDGREEN" -> CommandType.LED_G
            else -> CommandType.LED_OFF
          }
          require(parts.size == 1) { "Line $lineNumber: ${type.name} takes no arguments" }
          commands.add(DuckyCommand(type, emptyList(), lineNumber))
        }

        "STRINGDELAY" -> {
          val delayMs = parts.getOrNull(1)?.toIntOrNull() ?: 0
          val text = expanded.drop(parts[0].length).trimStart()
            .drop(parts.getOrNull(1).orEmpty().length + 1)
          if (text.isEmpty()) {
            // Bare STRING_DELAY sets the one-shot per-character delay for the
            // next STRING/STRINGLN. With inline text it types immediately.
            commands.add(DuckyCommand(CommandType.STRING_DELAY, listOf(delayMs.toString()), lineNumber))
          } else {
            commands.add(DuckyCommand(CommandType.STRING_DELAY, listOf(delayMs.toString(), text), lineNumber))
          }
        }

        "DEFAULTSTRINGDELAY" -> {
          val expression = line.drop(parts[0].length).trim()
          if (expression.isEmpty()) {
            variableSyntaxError(lineNumber, "DEFAULT_STRING_DELAY requires a time expression")
          }
          commands.add(DuckyCommand(CommandType.DEFAULT_STRING_DELAY, listOf(expression), lineNumber))
        }

        "DELAY" -> {
          val expression = line.drop(parts[0].length).trim().ifEmpty { "0" }
          commands.add(DuckyCommand(CommandType.DELAY, listOf(expression), lineNumber))
        }

        "DEFAULTDELAY" -> {
          val expression = line.drop(parts[0].length).trim()
          if (expression.isEmpty()) variableSyntaxError(lineNumber, "DEFAULT_DELAY requires a time expression")
          commands.add(DuckyCommand(CommandType.DEFAULTDELAY, listOf(expression), lineNumber))
        }

        "HOLD" -> {
          val key = parts.drop(1).joinToString(" ")
          commands.add(DuckyCommand(CommandType.HOLD, listOf(key), lineNumber))
        }

        "RELEASE" -> {
          val key = parts.drop(1).joinToString(" ")
          commands.add(DuckyCommand(CommandType.RELEASE, listOf(key), lineNumber))
        }

        "KEYDOWN" -> {
          val key = parts.drop(1).joinToString(" ")
          if (cmdRaw == "KEY_DOWN" && isNumericOperand(key)) {
            commands.add(DuckyCommand(CommandType.RAW_KEY_DOWN, listOf(key), lineNumber))
          } else {
            commands.add(DuckyCommand(CommandType.KEYDOWN, listOf(key), lineNumber))
          }
        }

        "KEYUP" -> {
          val key = parts.drop(1).joinToString(" ")
          if (cmdRaw == "KEY_UP" && isNumericOperand(key)) {
            commands.add(DuckyCommand(CommandType.RAW_KEY_UP, listOf(key), lineNumber))
          } else {
            commands.add(DuckyCommand(CommandType.KEYUP, listOf(key), lineNumber))
          }
        }

        "KEYCODE", "INJECT" -> {
          val expression = line.drop(parts[0].length).trim()
          require(expression.isNotEmpty()) { "Line $lineNumber: ${cmdRaw} requires a key code" }
          commands.add(DuckyCommand(CommandType.KEYCODE, listOf(expression), lineNumber))
        }

        "MODDOWN", "MODUP" -> {
          val expression = line.drop(parts[0].length).trim()
          require(expression.isNotEmpty()) { "Line $lineNumber: ${cmdRaw} requires a modifier value" }
          val type = if (cmd == "MODDOWN") CommandType.RAW_MOD_DOWN else CommandType.RAW_MOD_UP
          commands.add(DuckyCommand(type, listOf(expression), lineNumber))
        }

        "MODKEYDOWN", "MODKEYUP" -> {
          val args = parts.drop(1)
          require(args.size == 2) { "Line $lineNumber: ${cmdRaw} requires a modifier and a usage" }
          val type = if (cmd == "MODKEYDOWN") CommandType.RAW_MOD_KEY_DOWN else CommandType.RAW_MOD_KEY_UP
          commands.add(DuckyCommand(type, args, lineNumber))
        }

        "MEDIA" -> {
          val name = parts.getOrNull(1)?.uppercase(Locale.US)
          require(name != null) { "Line $lineNumber: MEDIA requires a key name" }
          commands.add(DuckyCommand(CommandType.MEDIA_KEY, listOf(name), lineNumber))
        }

        "LEFTCLICK" -> commands.add(DuckyCommand(CommandType.MOUSE_CLICK, listOf("LEFT", "1"), lineNumber))
        "RIGHTCLICK" -> commands.add(DuckyCommand(CommandType.MOUSE_CLICK, listOf("RIGHT", "1"), lineNumber))
        "MIDDLECLICK", "WHEELCLICK" ->
          commands.add(DuckyCommand(CommandType.MOUSE_CLICK, listOf("MIDDLE", "1"), lineNumber))

        "MOUSEMOVE" -> {
          val dx = parts.getOrNull(1)?.toIntOrNull()
          val dy = parts.getOrNull(2)?.toIntOrNull()
          require(dx != null && dy != null) { "Line $lineNumber: MOUSE_MOVE requires x and y" }
          commands.add(DuckyCommand(CommandType.MOUSE_MOVE, listOf(dx.toString(), dy.toString(), "1"), lineNumber))
        }

        "MOUSESCROLL" -> {
          val delta = parts.getOrNull(1)?.toIntOrNull()
          require(delta != null) { "Line $lineNumber: MOUSE_SCROLL requires a delta" }
          val direction = if (delta < 0) "DOWN" else "UP"
          commands.add(
            DuckyCommand(
              CommandType.MOUSE_SCROLL,
              listOf(direction, kotlin.math.abs(delta).toString()),
              lineNumber,
            ),
          )
        }

        "GLOBE", "SYSRQ" -> {
          val key = line.drop(parts[0].length).trim()
          require(key.isNotEmpty()) { "Line $lineNumber: ${cmdRaw} requires a key" }
          val type = if (cmd == "GLOBE") CommandType.GLOBE else CommandType.SYSRQ
          commands.add(DuckyCommand(type, listOf(key), lineNumber))
        }

        "ALTCHAR" -> {
          val digits = line.drop(parts[0].length).trim()
          require(digits.isNotEmpty() && digits.all { it in '0'..'9' }) {
            "Line $lineNumber: ALTCHAR requires decimal digits"
          }
          commands.add(DuckyCommand(CommandType.ALTCHAR, listOf(digits), lineNumber))
        }

        "ALTSTRING", "ALTCODE" -> {
          val text = expanded.drop(parts[0].length + 1)
          require(text.isNotEmpty()) { "Line $lineNumber: ${cmdRaw} requires text" }
          commands.add(DuckyCommand(CommandType.ALTSTRING, listOf(text), lineNumber))
        }

        "DUCKYLANG" -> {
          val code = parts.getOrNull(1)
          require(code != null) { "Line $lineNumber: DUCKY_LANG requires a layout code" }
          commands.add(DuckyCommand(CommandType.DUCKY_LANG, listOf(code), lineNumber))
        }

        "EXFIL" -> {
          val expression = line.drop(parts[0].length).trim()
          require(expression.isNotEmpty()) { "Line $lineNumber: EXFIL requires a value" }
          commands.add(DuckyCommand(CommandType.EXFIL, listOf(expression), lineNumber))
        }

        "EXFILDELAY" -> {
          val expression = line.drop(parts[0].length).trim().ifEmpty { "0" }
          commands.add(DuckyCommand(CommandType.EXFIL_DELAY, listOf(expression), lineNumber))
        }

        "ID", "BTID", "BLEID" -> {
          // Identity is applied by the armed USB gadget profile before the
          // script runs; the in-script line is a DuckyScript no-op.
          commands.add(DuckyCommand(CommandType.IDENTITY, parts.drop(1), lineNumber))
        }

        "SAVEATTACKMODE" -> commands.add(DuckyCommand(CommandType.SAVE_ATTACKMODE, emptyList(), lineNumber))
        "RESTOREATTACKMODE" -> commands.add(DuckyCommand(CommandType.RESTORE_ATTACKMODE, emptyList(), lineNumber))
        "SAVEHOSTKEYBOARDLOCKSTATE" ->
          commands.add(DuckyCommand(CommandType.SAVE_LOCK_STATE, emptyList(), lineNumber))
        "RESTOREHOSTKEYBOARDLOCKSTATE" ->
          commands.add(DuckyCommand(CommandType.RESTORE_LOCK_STATE, emptyList(), lineNumber))

        "WAITFORCAPSON", "WAITFORCAPSOFF", "WAITFORCAPSCHANGE",
        "WAITFORNUMON", "WAITFORNUMOFF", "WAITFORNUMCHANGE",
        "WAITFORSCROLLON", "WAITFORSCROLLOFF", "WAITFORSCROLLCHANGE" -> {
          commands.add(
            DuckyCommand(
              CommandType.WAIT_FOR_LOCK_STATE,
              listOf(cmd.removePrefix("WAITFOR")),
              lineNumber,
            ),
          )
        }

        "HIDEPAYLOAD" -> commands.add(DuckyCommand(CommandType.HIDE_PAYLOAD, emptyList(), lineNumber))
        "RESTOREPAYLOAD" -> commands.add(DuckyCommand(CommandType.RESTORE_PAYLOAD, emptyList(), lineNumber))
        "RESTARTPAYLOAD" -> commands.add(DuckyCommand(CommandType.RESTART_PAYLOAD, emptyList(), lineNumber))
        "RESET" -> commands.add(DuckyCommand(CommandType.RESET_INPUT, emptyList(), lineNumber))

        "WAITFORSTORAGEACTIVITY" ->
          commands.add(DuckyCommand(CommandType.STORAGE_WAIT, listOf("activity"), lineNumber))

        "WAITFORSTORAGEINACTIVITY" ->
          commands.add(DuckyCommand(CommandType.STORAGE_WAIT, listOf("inactivity"), lineNumber))

        "ENABLESYSTEMLEDS", "DISABLESYSTEMLEDS" -> {
          commands.add(
            DuckyCommand(
              CommandType.SYSTEM_LEDS,
              listOf(if (cmd == "ENABLESYSTEMLEDS") "1" else "0"),
              lineNumber,
            ),
          )
        }

        "INJECTMOD" -> {
          val args = parts.drop(1)
          commands.add(DuckyCommand(CommandType.INJECT_MOD, args, lineNumber))
        }

        "INJECTVAR" -> {
          val expression = line.drop(parts[0].length).trim()
          require(expression.isNotEmpty()) { "Line $lineNumber: INJECT_VAR requires a scancode variable" }
          commands.add(DuckyCommand(CommandType.INJECT_VAR, listOf(expression), lineNumber))
        }

        "MOUSE", "POINTER" -> {
          val action = parts.getOrNull(1)?.uppercase(Locale.US) ?: ""
          when (action) {
            "CLICK" -> {
              val button = parts.getOrNull(2)?.uppercase(Locale.US) ?: ""
              val count = parts.getOrNull(3)?.toIntOrNull() ?: 1
              if (button.isNotEmpty()) {
                commands.add(DuckyCommand(CommandType.MOUSE_CLICK, listOf(button, count.toString()), lineNumber))
              } else {
                commands.add(DuckyCommand(CommandType.UNKNOWN, listOf(line), lineNumber))
              }
            }

            "HOLD" -> {
              val button = parts.getOrNull(2)?.uppercase(Locale.US) ?: ""
              val dx = parts.getOrNull(3)?.toIntOrNull() ?: 0
              val dy = parts.getOrNull(4)?.toIntOrNull() ?: 0
              val count = parts.getOrNull(5)?.toIntOrNull() ?: 1
              if (button.isNotEmpty()) {
                commands.add(DuckyCommand(CommandType.MOUSE_HOLD, listOf(button, dx.toString(), dy.toString(), count.toString()), lineNumber))
              } else {
                commands.add(DuckyCommand(CommandType.UNKNOWN, listOf(line), lineNumber))
              }
            }

            "DRAG" -> {
              val button = parts.getOrNull(2)?.uppercase(Locale.US) ?: ""
              val dx = parts.getOrNull(3)?.toIntOrNull() ?: 0
              val dy = parts.getOrNull(4)?.toIntOrNull() ?: 0
              val count = parts.getOrNull(5)?.toIntOrNull() ?: 1
              if (button.isNotEmpty()) {
                commands.add(DuckyCommand(CommandType.MOUSE_DRAG, listOf(button, dx.toString(), dy.toString(), count.toString()), lineNumber))
              } else {
                commands.add(DuckyCommand(CommandType.UNKNOWN, listOf(line), lineNumber))
              }
            }

            "MOVE" -> {
              val dx = parts.getOrNull(2)?.toIntOrNull()
              val dy = parts.getOrNull(3)?.toIntOrNull()
              val count = parts.getOrNull(4)?.toIntOrNull() ?: 1
              if (dx != null && dy != null) {
                commands.add(DuckyCommand(CommandType.MOUSE_MOVE, listOf(dx.toString(), dy.toString(), count.toString()), lineNumber))
              } else {
                commands.add(DuckyCommand(CommandType.UNKNOWN, listOf(line), lineNumber))
              }
            }

            "SCROLL" -> {
              val dir = parts.getOrNull(2)?.uppercase(Locale.US) ?: ""
              val count = parts.getOrNull(3)?.toIntOrNull() ?: 1
              if (dir == "UP" || dir == "DOWN") {
                commands.add(DuckyCommand(CommandType.MOUSE_SCROLL, listOf(dir, count.toString()), lineNumber))
              } else {
                commands.add(DuckyCommand(CommandType.UNKNOWN, listOf(line), lineNumber))
              }
            }

            else -> commands.add(DuckyCommand(CommandType.UNKNOWN, listOf(line), lineNumber))
          }
        }

        "WHILE" -> {
          val condition = parseCondition(parts, keywordWords = 1, suffix = "DO", lineNumber = lineNumber)
          commands.add(DuckyCommand(CommandType.WHILE, listOf(condition), lineNumber))
        }

        "ENDWHILE", "ENDWHILE()" -> commands.add(DuckyCommand(CommandType.END_WHILE, emptyList(), lineNumber))

        "IF" -> {
          val condition = parseCondition(parts, keywordWords = 1, suffix = "THEN", lineNumber = lineNumber)
          commands.add(DuckyCommand(CommandType.IF, listOf(condition), lineNumber))
        }

        "ELSE" -> {
          if (parts.size > 1 && parts[1].equals("IF", ignoreCase = true)) {
            val condition = parseCondition(parts, keywordWords = 2, suffix = "THEN", lineNumber = lineNumber)
            commands.add(DuckyCommand(CommandType.ELSE_IF, listOf(condition), lineNumber))
          } else {
            commands.add(DuckyCommand(CommandType.ELSE, emptyList(), lineNumber))
          }
        }

        "ELSEIF" -> {
          // One-word ELSE_IF is documented and common; the two-word ELSE IF is
          // handled by the ELSE branch above.
          val condition = parseCondition(parts, keywordWords = 1, suffix = "THEN", lineNumber = lineNumber)
          commands.add(DuckyCommand(CommandType.ELSE_IF, listOf(condition), lineNumber))
        }

        "ENDIF", "ENDIF()" -> commands.add(DuckyCommand(CommandType.END_IF, emptyList(), lineNumber))
        "}" -> commands.add(DuckyCommand(CommandType.END_IF, emptyList(), lineNumber))

        "FUNCTION" -> {
          val (funcName, funcArgs) = extractFunctionSignature(line)
          funcArgs.forEach {
            require(normalizeVariableName(it) !in DuckyScriptVariables.reserved) {
              "Line $lineNumber: reserved variable $it cannot be a function parameter"
            }
          }
          commands.add(DuckyCommand(CommandType.FUNCTION, listOf(funcName, *funcArgs.toTypedArray()), lineNumber))
        }

        "ENDFUNCTION" -> commands.add(DuckyCommand(CommandType.END_FUNCTION, emptyList(), lineNumber))

        "RETURN" -> {
          val value = line.drop(parts[0].length).trim()
          commands.add(DuckyCommand(CommandType.RETURN, if (value.isEmpty()) emptyList() else listOf(value), lineNumber))
        }

        "VAR" -> {
          val declaration = varDeclRegex.matchEntire(line)
            ?: variableSyntaxError(lineNumber, "VAR requires a valid variable name")
          val varName = declaration.groupValues[1]
          val expr = (declaration.groups[2]?.value ?: declaration.groups[3]?.value)?.trim()
          if (expr != null && expr.isEmpty()) variableSyntaxError(lineNumber, "Expected a value after '='")
          requireWritableVariable(varName, lineNumber)
          commands.add(DuckyCommand(CommandType.VAR, listOf(varName, expr ?: "0"), lineNumber))
        }

        "ATTACKMODE" -> {
          val args = parts.drop(1)
          parseAttackModeSpec(args, lineNumber)
          commands.add(DuckyCommand(CommandType.ATTACKMODE, args, lineNumber))
        }

        "REPEAT" -> {
          val count = parts.getOrNull(1)?.toIntOrNull()
          require(count != null && count in 1..MAX_SCRIPT_REPEATS) {
            "Line $lineNumber: REPEAT requires a count from 1 to $MAX_SCRIPT_REPEATS"
          }
          require(count <= remainingRepeats) {
            "Line $lineNumber: REPEAT exceeds the script limit of $MAX_SCRIPT_REPEATS repetitions"
          }
          remainingRepeats -= count
          commands.add(DuckyCommand(CommandType.REPEAT, listOf(count.toString()), lineNumber))
        }

        "RANDOMLOWERCASELETTER" -> {
          val count = parts.getOrNull(1)?.toIntOrNull() ?: 1
          commands.add(DuckyCommand(CommandType.RANDOM_LOWERCASE_LETTER, listOf(count.toString()), lineNumber))
        }

        "RANDOMUPPERCASELETTER" -> {
          val count = parts.getOrNull(1)?.toIntOrNull() ?: 1
          commands.add(DuckyCommand(CommandType.RANDOM_UPPERCASE_LETTER, listOf(count.toString()), lineNumber))
        }

        "RANDOMLETTER" -> {
          val count = parts.getOrNull(1)?.toIntOrNull() ?: 1
          commands.add(DuckyCommand(CommandType.RANDOM_LETTER, listOf(count.toString()), lineNumber))
        }

        "RANDOMNUMBER" -> {
          val count = parts.getOrNull(1)?.toIntOrNull() ?: 1
          commands.add(DuckyCommand(CommandType.RANDOM_NUMBER, listOf(count.toString()), lineNumber))
        }

        "RANDOMSPECIAL" -> {
          val count = parts.getOrNull(1)?.toIntOrNull() ?: 1
          commands.add(DuckyCommand(CommandType.RANDOM_SPECIAL, listOf(count.toString()), lineNumber))
        }

        "RANDOMCHAR" -> {
          val count = parts.getOrNull(1)?.toIntOrNull() ?: 1
          commands.add(DuckyCommand(CommandType.RANDOM_CHAR, listOf(count.toString()), lineNumber))
        }

        "CALL", "CALLFUNCTION" -> {
          val rest = line.drop(parts[0].length).trim()
          require(rest.isNotEmpty()) { "Line $lineNumber: CALL requires a function" }
          val call = functionCallRegex.matchEntire(rest)
          if (call != null) {
            val name = call.groupValues[1]
            val args = call.groupValues[2].split(",").map { it.trim() }.filter { it.isNotEmpty() }
            commands.add(DuckyCommand(CommandType.CALL_FUNCTION, listOf(name, *args.toTypedArray()), lineNumber))
          } else {
            val name = rest.takeWhile { !it.isWhitespace() }
            require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) {
              "Line $lineNumber: CALL requires a function name"
            }
            commands.add(DuckyCommand(CommandType.CALL_FUNCTION, listOf(name), lineNumber))
          }
        }

        in modifierCommands -> {
          require(isLegacyKeyCombo(line)) { "Line $lineNumber: invalid key combination '$line'" }
          val upperLine = line.uppercase(Locale.US)
          commands.add(DuckyCommand(CommandType.MODIFIER_COMBO, listOf(upperLine), lineNumber))
        }

        "MENU", "APP" -> commands.add(DuckyCommand(CommandType.MENU, emptyList(), lineNumber))
        "ENTER" -> commands.add(DuckyCommand(CommandType.ENTER, emptyList(), lineNumber))
        "ESCAPE", "ESC" -> commands.add(DuckyCommand(CommandType.ESCAPE, emptyList(), lineNumber))
        "BACKSPACE", "BKSP" -> commands.add(DuckyCommand(CommandType.BACKSPACE, emptyList(), lineNumber))
        "TAB" -> commands.add(DuckyCommand(CommandType.TAB, emptyList(), lineNumber))
        "SPACE" -> commands.add(DuckyCommand(CommandType.SPACE, emptyList(), lineNumber))
        "CAPSLOCK" -> commands.add(DuckyCommand(CommandType.CAPSLOCK, emptyList(), lineNumber))
        "NUMLOCK" -> commands.add(DuckyCommand(CommandType.NUMLOCK, emptyList(), lineNumber))
        "SCROLLLOCK" -> commands.add(DuckyCommand(CommandType.SCROLLLOCK, emptyList(), lineNumber))
        "PRINTSCREEN", "PRINTSCRN", "PRTSCN" -> commands.add(DuckyCommand(CommandType.PRINTSCREEN, emptyList(), lineNumber))
        "PAUSE", "BREAK" -> commands.add(DuckyCommand(CommandType.PAUSE, emptyList(), lineNumber))
        "INSERT", "INS" -> commands.add(DuckyCommand(CommandType.INSERT, emptyList(), lineNumber))
        "HOME" -> commands.add(DuckyCommand(CommandType.HOME, emptyList(), lineNumber))
        "PAGEUP" -> commands.add(DuckyCommand(CommandType.PAGEUP, emptyList(), lineNumber))
        "PAGEDOWN" -> commands.add(DuckyCommand(CommandType.PAGEDOWN, emptyList(), lineNumber))
        "DELETE", "DEL" -> commands.add(DuckyCommand(CommandType.DELETE, emptyList(), lineNumber))
        "END" -> commands.add(DuckyCommand(CommandType.END, emptyList(), lineNumber))
        "UP", "UPARROW" -> commands.add(DuckyCommand(CommandType.UP, emptyList(), lineNumber))
        "DOWN", "DOWNARROW" -> commands.add(DuckyCommand(CommandType.DOWN, emptyList(), lineNumber))
        "LEFT", "LEFTARROW" -> commands.add(DuckyCommand(CommandType.LEFT, emptyList(), lineNumber))
        "RIGHT", "RIGHTARROW" -> commands.add(DuckyCommand(CommandType.RIGHT, emptyList(), lineNumber))
        "F1" -> commands.add(DuckyCommand(CommandType.F1, emptyList(), lineNumber))
        "F2" -> commands.add(DuckyCommand(CommandType.F2, emptyList(), lineNumber))
        "F3" -> commands.add(DuckyCommand(CommandType.F3, emptyList(), lineNumber))
        "F4" -> commands.add(DuckyCommand(CommandType.F4, emptyList(), lineNumber))
        "F5" -> commands.add(DuckyCommand(CommandType.F5, emptyList(), lineNumber))
        "F6" -> commands.add(DuckyCommand(CommandType.F6, emptyList(), lineNumber))
        "F7" -> commands.add(DuckyCommand(CommandType.F7, emptyList(), lineNumber))
        "F8" -> commands.add(DuckyCommand(CommandType.F8, emptyList(), lineNumber))
        "F9" -> commands.add(DuckyCommand(CommandType.F9, emptyList(), lineNumber))
        "F10" -> commands.add(DuckyCommand(CommandType.F10, emptyList(), lineNumber))
        "F11" -> commands.add(DuckyCommand(CommandType.F11, emptyList(), lineNumber))
        "F12" -> commands.add(DuckyCommand(CommandType.F12, emptyList(), lineNumber))
        "F13" -> commands.add(DuckyCommand(CommandType.F13, emptyList(), lineNumber))
        "F14" -> commands.add(DuckyCommand(CommandType.F14, emptyList(), lineNumber))
        "F15" -> commands.add(DuckyCommand(CommandType.F15, emptyList(), lineNumber))
        "F16" -> commands.add(DuckyCommand(CommandType.F16, emptyList(), lineNumber))
        "F17" -> commands.add(DuckyCommand(CommandType.F17, emptyList(), lineNumber))
        "F18" -> commands.add(DuckyCommand(CommandType.F18, emptyList(), lineNumber))
        "F19" -> commands.add(DuckyCommand(CommandType.F19, emptyList(), lineNumber))
        "F20" -> commands.add(DuckyCommand(CommandType.F20, emptyList(), lineNumber))
        "F21" -> commands.add(DuckyCommand(CommandType.F21, emptyList(), lineNumber))
        "F22" -> commands.add(DuckyCommand(CommandType.F22, emptyList(), lineNumber))
        "F23" -> commands.add(DuckyCommand(CommandType.F23, emptyList(), lineNumber))
        "F24" -> commands.add(DuckyCommand(CommandType.F24, emptyList(), lineNumber))

        "MEDIAPLAYPAUSE", "PLAYPAUSE" -> commands.add(DuckyCommand(CommandType.MEDIA_PLAYPAUSE, emptyList(), lineNumber))
        "MEDIASTOP", "STOPCD" -> commands.add(DuckyCommand(CommandType.MEDIA_STOP, emptyList(), lineNumber))
        "MEDIAPREV", "PREVIOUSSONG" -> commands.add(DuckyCommand(CommandType.MEDIA_PREV, emptyList(), lineNumber))
        "MEDIANEXT", "NEXTSONG" -> commands.add(DuckyCommand(CommandType.MEDIA_NEXT, emptyList(), lineNumber))
        "MEDIAVOLUMEUP", "VOLUMEUP" -> commands.add(DuckyCommand(CommandType.MEDIA_VOLUMEUP, emptyList(), lineNumber))
        "MEDIAVOLUMEDOWN", "VOLUMEDOWN" -> commands.add(DuckyCommand(CommandType.MEDIA_VOLUMEDOWN, emptyList(), lineNumber))
        "MEDIAMUTE", "MUTE" -> commands.add(DuckyCommand(CommandType.MEDIA_MUTE, emptyList(), lineNumber))

        "NUMPAD0", "KP0" -> commands.add(DuckyCommand(CommandType.NUMPAD_0, emptyList(), lineNumber))
        "NUMPAD1", "KP1" -> commands.add(DuckyCommand(CommandType.NUMPAD_1, emptyList(), lineNumber))
        "NUMPAD2", "KP2" -> commands.add(DuckyCommand(CommandType.NUMPAD_2, emptyList(), lineNumber))
        "NUMPAD3", "KP3" -> commands.add(DuckyCommand(CommandType.NUMPAD_3, emptyList(), lineNumber))
        "NUMPAD4", "KP4" -> commands.add(DuckyCommand(CommandType.NUMPAD_4, emptyList(), lineNumber))
        "NUMPAD5", "KP5" -> commands.add(DuckyCommand(CommandType.NUMPAD_5, emptyList(), lineNumber))
        "NUMPAD6", "KP6" -> commands.add(DuckyCommand(CommandType.NUMPAD_6, emptyList(), lineNumber))
        "NUMPAD7", "KP7" -> commands.add(DuckyCommand(CommandType.NUMPAD_7, emptyList(), lineNumber))
        "NUMPAD8", "KP8" -> commands.add(DuckyCommand(CommandType.NUMPAD_8, emptyList(), lineNumber))
        "NUMPAD9", "KP9" -> commands.add(DuckyCommand(CommandType.NUMPAD_9, emptyList(), lineNumber))
        "NUMPADPLUS", "KPPLUS" -> commands.add(DuckyCommand(CommandType.NUMPAD_PLUS, emptyList(), lineNumber))
        "NUMPADMINUS", "KPMINUS" -> commands.add(DuckyCommand(CommandType.NUMPAD_MINUS, emptyList(), lineNumber))
        "NUMPADMULTIPLY", "KPASTERISK" -> commands.add(DuckyCommand(CommandType.NUMPAD_MULTIPLY, emptyList(), lineNumber))
        "NUMPADDIVIDE", "KPSLASH" -> commands.add(DuckyCommand(CommandType.NUMPAD_DIVIDE, emptyList(), lineNumber))
        "NUMPADENTER", "KPENTER" -> commands.add(DuckyCommand(CommandType.NUMPAD_ENTER, emptyList(), lineNumber))
        "NUMPADPERIOD", "KPDOT" -> commands.add(DuckyCommand(CommandType.NUMPAD_PERIOD, emptyList(), lineNumber))

        else -> {
          val m = functionCallRegex.matchEntire(line)
          if (m != null) {
            val name = m.groupValues[1]
            val rawArgs = m.groupValues.getOrNull(2).orEmpty()
            if (name.equals(DuckyScriptHostOs.detectFunction, ignoreCase = true)) {
              require(rawArgs.isBlank()) { "Line $lineNumber: DETECT_OS() takes no arguments" }
              commands.add(DuckyCommand(CommandType.DETECT_OS, emptyList(), lineNumber))
            } else {
              val args = rawArgs.split(",").map { it.trim() }.filter { it.isNotEmpty() }
              commands.add(DuckyCommand(CommandType.CALL_FUNCTION, listOf(name, *args.toTypedArray()), lineNumber))
            }
          } else if (isLegacyKeyCombo(line)) {
            commands.add(DuckyCommand(CommandType.MODIFIER_COMBO, listOf(line.uppercase(Locale.US)), lineNumber))
          } else {
            // Never turn an unsupported command into keystrokes. Before this
            // change a line such as "STAGE 1" fell through to the combo path
            // and typed "1"; an explicit error is the safe DS1/DS3 behavior.
            throw IllegalArgumentException("Line $lineNumber: unsupported command '${parts[0]}'")
          }
        }
      }
    }

    val missingEnd = when {
      inExtension -> "END_EXTENSION"
      inRemBlock -> "END_REM"
      else -> stringBlockType?.let { "END_${it.name}" }
    }
    require(missingEnd == null) { "Line $blockStart: missing $missingEnd" }
    validateControlFlow(commands)
    validateButtonBlocks(commands)
    validateExpressions(commands)
    return commands
  }

  /**
   * DuckyScript 3.0 compile-time layer.
   *
   * The guards physically include or exclude source lines before parsing, so
   * excluded text can contain commands this engine does not implement. The
   * inline `REPEAT <n> <command>` form copies the command text `n` times.
   * Both passes are block-aware: directives inside REM, REM_BLOCK and STRING
   * blocks are literal content, while EXTENSION bodies are preprocessed like
   * any other payload code so their DEFINEs and guards work. Excluded lines
   * keep their original line numbers (they are blanked, not removed).
   */
  private fun preprocessSource(lines: List<String>): List<Pair<Int, String>> {
    return expandInlineRepeats(applyDefinedGuards(lines))
  }

  private fun applyDefinedGuards(lines: List<String>): List<String> {
    class GuardFrame(val line: Int, val condition: Boolean, var elseSeen: Boolean = false)

    val output = ArrayList<String>(lines.size)
    val frames = ArrayDeque<GuardFrame>()
    val guardDefines = HashMap<String, String>()
    var inRemBlock = false
    var stringBlockEnd: String? = null

    fun included(): Boolean = frames.all { if (it.elseSeen) !it.condition else it.condition }

    fun keywordOf(line: String): String =
      line.trim().takeWhile { !it.isWhitespace() }.uppercase(Locale.US)

    fun restAfterKeyword(line: String): String {
      val trimmed = line.trim()
      return trimmed.dropWhile { !it.isWhitespace() }.trim()
    }

    for ((index, raw) in lines.withIndex()) {
      val lineNumber = index + 1
      val trimmed = raw.trim()
      val keyword = keywordOf(raw)

      if (stringBlockEnd != null) {
        if (trimmed.equals("END_STRING", ignoreCase = true) ||
          trimmed.equals("END_STRINGLN", ignoreCase = true)
        ) {
          stringBlockEnd = null
        }
        output.add(if (included()) raw else "")
        continue
      }
      if (inRemBlock) {
        if (trimmed.equals("END_REM", ignoreCase = true)) inRemBlock = false
        output.add(if (included()) raw else "")
        continue
      }
      if (keyword == "REM") {
        output.add(if (included()) raw else "")
        continue
      }
      if (keyword == "REM_BLOCK") {
        inRemBlock = true
        output.add(if (included()) raw else "")
        continue
      }
      val blockType = embeddedStringType(keyword)
      if (blockType != null && restAfterKeyword(raw).isEmpty()) {
        stringBlockEnd = "END_${blockType.name}"
        output.add(if (included()) raw else "")
        continue
      }

      when (keyword.replace("_", "")) {
        "IFDEFINEDTRUE", "IFNOTDEFINEDTRUE" -> {
          require(frames.size < MAX_DEFINED_GUARDS) {
            "Line $lineNumber: too many nested IF_DEFINED blocks"
          }
          val label = restAfterKeyword(raw).trim().removePrefix("#").uppercase(Locale.US)
          val value = if (label.isEmpty()) null else guardDefines[label]
          var condition = isTruthyDefine(value)
          if (keyword.replace("_", "") == "IFNOTDEFINEDTRUE") condition = !condition
          frames.addLast(GuardFrame(lineNumber, condition))
          output.add("")
        }

        "ELSEDEFINED" -> {
          val top = frames.lastOrNull()
            ?: throw IllegalArgumentException("Line $lineNumber: ELSE_DEFINED without IF_DEFINED_TRUE")
          top.elseSeen = !top.elseSeen
          output.add("")
        }

        "ENDIFDEFINED" -> {
          require(frames.isNotEmpty()) {
            "Line $lineNumber: END_IF_DEFINED without IF_DEFINED_TRUE"
          }
          frames.removeLast()
          output.add("")
        }

        "DEFINE" -> {
          if (!included()) {
            output.add("")
          } else {
            defineDeclaration.matchEntire(raw.trimStart())?.let { declaration ->
              val label = declaration.groupValues[1].removePrefix("#").uppercase(Locale.US)
              guardDefines[label] = declaration.groupValues[2]
            }
            output.add(raw)
          }
        }

        else -> output.add(if (included()) raw else "")
      }
    }

    val unclosed = frames.lastOrNull()
    if (unclosed != null) {
      throw IllegalArgumentException("Line ${unclosed.line}: missing END_IF_DEFINED")
    }
    return output
  }

  private fun isTruthyDefine(value: String?): Boolean {
    if (value == null) return false
    val v = value.trim()
    if (v.equals("TRUE", ignoreCase = true)) return true
    if (v.equals("FALSE", ignoreCase = true)) return false
    val numeric = when {
      v.startsWith("0x", ignoreCase = true) -> v.substring(2).toLongOrNull(16)
      v.startsWith("-0x", ignoreCase = true) -> v.substring(3).toLongOrNull(16)?.let { -it }
      else -> v.toLongOrNull()
    }
    return numeric != null && numeric != 0L
  }

  private fun expandInlineRepeats(lines: List<String>): List<Pair<Int, String>> {
    var current = lines.mapIndexed { index, text -> (index + 1) to text }
    var remaining = MAX_SCRIPT_REPEATS
    var passes = 0
    while (true) {
      var changed = false
      val next = ArrayList<Pair<Int, String>>(current.size)
      var inRemBlock = false
      var stringBlockEnd: String? = null
      for ((lineNumber, raw) in current) {
        val trimmed = raw.trim()
        val keyword = trimmed.takeWhile { !it.isWhitespace() }.uppercase(Locale.US)
        if (stringBlockEnd != null) {
          if (trimmed.equals("END_STRING", ignoreCase = true) ||
            trimmed.equals("END_STRINGLN", ignoreCase = true)
          ) {
            stringBlockEnd = null
          }
          next.add(lineNumber to raw)
          continue
        }
        if (inRemBlock) {
          if (trimmed.equals("END_REM", ignoreCase = true)) inRemBlock = false
          next.add(lineNumber to raw)
          continue
        }
        if (keyword == "REM") {
          next.add(lineNumber to raw)
          continue
        }
        if (keyword == "REM_BLOCK") {
          inRemBlock = true
          next.add(lineNumber to raw)
          continue
        }
        val rest = trimmed.dropWhile { !it.isWhitespace() }.trimStart()
        val blockType = embeddedStringType(keyword)
        if (blockType != null && rest.isEmpty()) {
          stringBlockEnd = "END_${blockType.name}"
          next.add(lineNumber to raw)
          continue
        }
        if (keyword.replace("_", "") == "REPEAT") {
          val countToken = rest.takeWhile { !it.isWhitespace() }
          val commandText = rest.drop(countToken.length).trimStart()
          val count = parseRepeatCountLiteral(countToken)
          if (count != null && commandText.isNotEmpty()) {
            require(count in 1..MAX_SCRIPT_REPEATS) {
              "Line $lineNumber: REPEAT requires a count from 1 to $MAX_SCRIPT_REPEATS"
            }
            require(count <= remaining) {
              "Line $lineNumber: REPEAT exceeds the script limit of $MAX_SCRIPT_REPEATS repetitions"
            }
            remaining -= count
            repeat(count) { next.add(lineNumber to commandText) }
            changed = true
            continue
          }
        }
        next.add(lineNumber to raw)
      }
      if (!changed) return next
      passes++
      require(passes <= MAX_REPEAT_EXPANSION_PASSES) {
        "REPEAT nesting exceeds $MAX_REPEAT_EXPANSION_PASSES expansion passes"
      }
      current = next
    }
  }

  private fun parseRepeatCountLiteral(token: String): Int? {
    if (token.isEmpty()) return null
    return if (token.startsWith("0x", ignoreCase = true)) {
      token.substring(2).toIntOrNull(16)
    } else {
      token.toIntOrNull()
    }
  }

  private fun isNumericOperand(value: String): Boolean {
    val v = value.trim()
    return v.matches(Regex("0[xX][0-9A-Fa-f]+")) || v.matches(Regex("[0-9]+"))
  }

  /**
   * Parse-time validation of IF/WHILE/TRY/FUNCTION/BUTTON_DEF nesting.
   *
   * The engine used to silently accept unbalanced blocks: a missing END_IF
   * dropped the rest of the branch, a missing END_WHILE could hang until the
   * user cancelled, and stray terminators were ignored. Imported payloads
   * must fail with a line number instead.
   */
  private fun validateControlFlow(commands: List<DuckyCommand>) {
    data class OpenBlock(val type: CommandType, val line: Int, var elseSeen: Boolean = false)
    val stack = ArrayDeque<OpenBlock>()

    fun pop(expected: CommandType, line: Int) {
      val top = stack.lastOrNull()
      require(top != null && top.type == expected) {
        "Line $line: unexpected ${expected.name.replace('_', ' ')} terminator"
      }
      stack.removeLast()
    }

    for (command in commands) {
      when (command.type) {
        CommandType.IF, CommandType.WHILE, CommandType.TRY,
        CommandType.FUNCTION, CommandType.BUTTON_DEF ->
          stack.addLast(OpenBlock(command.type, command.lineNumber))

        CommandType.ELSE_IF, CommandType.ELSE -> {
          val top = stack.lastOrNull()
          require(top != null && top.type == CommandType.IF) {
            "Line ${command.lineNumber}: ${command.type.name.replace('_', ' ')} without IF"
          }
          require(!top.elseSeen) {
            "Line ${command.lineNumber}: ELSE IF or ELSE after ELSE"
          }
          if (command.type == CommandType.ELSE) top.elseSeen = true
        }

        CommandType.CATCH -> {
          val top = stack.lastOrNull()
          require(top != null && top.type == CommandType.TRY) {
            "Line ${command.lineNumber}: CATCH without TRY"
          }
        }

        CommandType.END_IF -> pop(CommandType.IF, command.lineNumber)
        CommandType.END_WHILE -> pop(CommandType.WHILE, command.lineNumber)
        CommandType.END_TRY -> pop(CommandType.TRY, command.lineNumber)
        CommandType.END_FUNCTION -> pop(CommandType.FUNCTION, command.lineNumber)
        CommandType.END_BUTTON -> pop(CommandType.BUTTON_DEF, command.lineNumber)

        else -> Unit
      }
    }

    val open = stack.lastOrNull()
    if (open != null) {
      val closer = when (open.type) {
        CommandType.IF -> "END_IF"
        CommandType.WHILE -> "END_WHILE"
        CommandType.TRY -> "END_TRY"
        CommandType.FUNCTION -> "END_FUNCTION"
        else -> "END_BUTTON"
      }
      throw IllegalArgumentException("Line ${open.line}: missing $closer")
    }
  }

  /**
   * A line may be a DuckyScript 1.0/2.0 key combination only if every token is
   * a modifier or the single target key. Unknown words must never silently
   * become keystrokes.
   */
  private fun isLegacyKeyCombo(line: String): Boolean {
    val tokens = line.replace('-', ' ').trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (tokens.isEmpty()) return false
    var keys = 0
    for (token in tokens) {
      val upper = token.uppercase(Locale.US)
      if (HidSpec.modifierFor(upper) != null) continue
      if (HidSpec.keyCodeFor(upper) == null) return false
      keys++
    }
    return keys <= 1
  }

  private fun validateButtonBlocks(commands: List<DuckyCommand>) {
    val scopes = ArrayDeque<CommandType>()
    var buttonStart: Int? = null
    var buttonScopeDepth = 0
    for (command in commands) {
      when (command.type) {
        CommandType.IF, CommandType.WHILE, CommandType.TRY, CommandType.FUNCTION -> scopes.addLast(command.type)
        CommandType.BUTTON_DEF -> {
          require(buttonStart == null) { "Line ${command.lineNumber}: nested BUTTON_DEF" }
          buttonStart = command.lineNumber
          buttonScopeDepth = scopes.size
        }
        CommandType.END_BUTTON -> {
          require(buttonStart != null) { "Line ${command.lineNumber}: END_BUTTON without BUTTON_DEF" }
          require(scopes.size == buttonScopeDepth) { "Line ${command.lineNumber}: END_BUTTON crosses a block boundary" }
          buttonStart = null
        }
        CommandType.ELSE_IF, CommandType.ELSE, CommandType.CATCH,
        CommandType.END_IF, CommandType.END_WHILE, CommandType.END_TRY, CommandType.END_FUNCTION -> {
          val scope = when (command.type) {
            CommandType.ELSE_IF, CommandType.ELSE, CommandType.END_IF -> CommandType.IF
            CommandType.END_WHILE -> CommandType.WHILE
            CommandType.CATCH, CommandType.END_TRY -> CommandType.TRY
            else -> CommandType.FUNCTION
          }
          if (buttonStart != null) {
            require(scopes.size > buttonScopeDepth && scopes.lastOrNull() == scope) {
              "Line ${command.lineNumber}: BUTTON_DEF crosses a block boundary"
            }
          }
          if (command.type.name.startsWith("END_") && scopes.lastOrNull() == scope) scopes.removeLast()
        }
        else -> Unit
      }
    }
    require(buttonStart == null) { "Line $buttonStart: missing END_BUTTON" }
  }

  private fun validateExpressions(commands: List<DuckyCommand>) {
    val evaluator = ExpressionEvaluator()
    val functionNames = commands.asSequence()
      .filter { it.type == CommandType.FUNCTION }
      .map { it.args.first() }
      .toSet()
    for (command in commands) {
      if (command.type == CommandType.CALL_FUNCTION) {
        val name = command.args.firstOrNull() ?: ""
        if (name !in functionNames) {
          throw DuckyExpressionSyntaxException("Function '$name' is not declared").also {
            it.lineNumber = command.lineNumber
          }
        }
      }
      val expressions = when (command.type) {
        CommandType.VAR, CommandType.CALL_FUNCTION -> command.args.drop(1)
        CommandType.DELAY, CommandType.DEFAULTDELAY, CommandType.DEFAULT_DELAY,
        CommandType.DEFAULT_STRING_DELAY,
        CommandType.KEYCODE,
        CommandType.RAW_KEY_DOWN, CommandType.RAW_KEY_UP,
        CommandType.RAW_MOD_DOWN, CommandType.RAW_MOD_UP,
        CommandType.RAW_MOD_KEY_DOWN, CommandType.RAW_MOD_KEY_UP,
        CommandType.EXFIL, CommandType.EXFIL_DELAY,
        CommandType.INJECT_VAR, CommandType.RETURN,
        CommandType.IF, CommandType.ELSE_IF, CommandType.WHILE -> command.args
        else -> continue
      }
      for (expression in expressions) {
        if (expression.isBlank()) continue
        try {
          evaluator.validateSyntax(
            expression,
            onVariableRead = { name ->
              if (name == DuckyScriptVariables.BUTTON_PUSH_RECEIVED) readsButtonPress = true
            },
            onFunctionCall = { name ->
              if (name !in functionNames) throw DuckyExpressionSyntaxException("Function '$name' is not declared")
            },
          )
        } catch (e: DuckyExpressionSyntaxException) {
          e.lineNumber = command.lineNumber
          throw e
        }
      }
    }
  }

  private fun normalizeVariableName(name: String): String = "\$${name.trim().removePrefix("$")}"

  private fun variableSyntaxError(line: Int, message: String): Nothing {
    throw DuckyExpressionSyntaxException(message).also { it.lineNumber = line }
  }

  private fun requireWritableVariable(name: String, lineNumber: Int) {
    val key = normalizeVariableName(name)
    if (key in DuckyScriptVariables.readOnly) {
      variableSyntaxError(lineNumber, "$name is read-only")
    }
    if (key in DuckyScriptVariables.unavailable) {
      variableSyntaxError(lineNumber, "$name is a Hak5 variable unavailable in TapDucky")
    }
  }

  private fun extractFunctionSignature(line: String): Pair<String, List<String>> {
    val trimmed = line.trim()
    val regex = Regex("^FUNCTION\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*(\\((.*)\\))?\\s*$", RegexOption.IGNORE_CASE)
    val m = regex.find(trimmed)
    if (m != null) {
      val name = m.groupValues[1]
      val rawArgs = m.groupValues.getOrNull(3).orEmpty()
      val args = rawArgs.split(",").map { it.trim() }.filter { it.isNotEmpty() }
      return name to args
    }
    val parts = trimmed.split(Pattern.compile("\\s+"))
    val raw = parts.getOrNull(1) ?: ""
    return raw.removeSuffix("()") to emptyList()
  }

  private fun parseCondition(parts: List<String>, keywordWords: Int, suffix: String, lineNumber: Int): String {
    val end = if (parts.last().equals(suffix, ignoreCase = true) || parts.last() == "{") {
      parts.lastIndex
    } else {
      parts.size
    }
    if (end <= keywordWords) variableSyntaxError(lineNumber, "Expected a condition")
    val condition = stripOuterParensIfWhole(parts.subList(keywordWords, end).joinToString(" "))
    if (condition.isBlank()) variableSyntaxError(lineNumber, "Expected a condition")
    return condition
  }

  private fun stripOuterParensIfWhole(s: String): String {
    val t = s.trim()
    if (t.length < 2) return t
    if (t.first() != '(' || t.last() != ')') return t
    var depth = 0
    for (i in t.indices) {
      when (t[i]) {
        '(' -> depth++
        ')' -> depth--
      }
      if (depth == 0 && i != t.lastIndex) return t
      if (depth < 0) return t
    }
    if (depth != 0) return t
    return t.substring(1, t.lastIndex).trim()
  }

  /** Strip the optional single-line block closer: STRING hi END_STRING. */
  private fun stripTrailingStringCloser(text: String): String {
    val trimmedEnd = text.trimEnd()
    for (closer in listOf("END_STRINGLN", "END_STRING")) {
      if (!trimmedEnd.endsWith(closer, ignoreCase = true)) continue
      val start = trimmedEnd.length - closer.length
      if (start > 0 && !trimmedEnd[start - 1].isWhitespace()) continue
      return trimmedEnd.substring(0, start).trimEnd()
    }
    return text
  }

  private fun expandDefines(line: String): String {
    if (defines.isEmpty()) return line
    val pattern = definePattern ?: defines.keys.sortedByDescending { it.length }
      .joinToString("|") { label ->
        val literal = Regex.escape(label)
        if (label.startsWith('#')) literal else "(?<!\\S)$literal(?!\\S)"
      }.toRegex().also { definePattern = it }
    return pattern.replace(line) { match ->
      defines.getValue(match.value)
    }
  }

  fun getDefaultDelay(): Int = 0
}

private fun endButtonIndex(commands: List<DuckyCommand>, start: Int, endExclusive: Int): Int =
  (start + 1 until endExclusive).firstOrNull { commands[it].type == CommandType.END_BUTTON }
    ?: throw IllegalArgumentException("Line ${commands[start].lineNumber}: missing END_BUTTON in this block")

private class StopPayloadSignal : RuntimeException()

private class TimingController(
  private val delayMultiplier: Double,
  private val onClamp: (String) -> Unit,
) {
  private val maxMs = 5 * 60 * 1000

  fun scaleMs(rawMs: Int, reportClamp: Boolean = true): Int {
    val scaled = (rawMs * delayMultiplier).toLong()
    val clamped = scaled.coerceIn(0, maxMs.toLong()).toInt()
    if (reportClamp && scaled != clamped.toLong()) {
      onClamp("Delay clamped from ${scaled}ms to ${clamped}ms")
    }
    return clamped
  }

  fun sleepMs(rawMs: Int) {
    val ms = scaleMs(rawMs).toLong()
    if (ms <= 0) return
    Thread.sleep(ms)
  }
}

class DuckyScriptExecutor(
  private val manager: GadgetManager,
  private val log: LogBus,
  private val delayMultiplier: Double = 1.0,
  private val executionId: String,
  private val canShowButtonPrompt: Boolean,
  private val emitExec: (Map<String, Any?>) -> Unit,
  private val shouldCancel: () -> Boolean,
) {
  private val cancelPollMs = 100L
  private var defaultDelay = 0
  private var defaultStringDelay = 0
  private var pendingStringDelay: Int? = null
  private val globalVariables = mutableMapOf<String, Int>()
  private val localScopes = ArrayDeque<MutableMap<String, Int>>()
  private val functions = mutableMapOf<String, FunctionDef>()
  private val heldKeyCodes = linkedSetOf<Int>()
  private var injectedModifierMask = 0
  private var heldModifierMask = 0

  private fun activeModifierMask(): Int = injectedModifierMask or heldModifierMask

  private fun consumeStringDelay(): Int {
    val delay = pendingStringDelay ?: defaultStringDelay
    pendingStringDelay = null
    return delay
  }
  private var heldMouseButtonsMask = 0
  private var callDepth = 0
  private val internalVariables = DuckyScriptVariables(
    manager::readScriptUsbVariable,
    manager::scriptKeyStroke,
    setConfigCount = manager::setScriptConfigurationCount,
    setExfilReflection = manager::setExfilReflectionEnabled,
  )
  private var scriptButtonRegistered = false
  private var buttonBody: List<DuckyCommand>? = null
  private val evaluator = ExpressionEvaluator(internalVariables::read)

  private fun registerScriptButton() {
    if (canShowButtonPrompt && !scriptButtonRegistered &&
      manager.enableScriptButton(executionId, internalVariables)
    ) {
      scriptButtonRegistered = true
      updateScriptButton()
    }
  }

  private fun updateScriptButton(suspended: Boolean = false) {
    if (!scriptButtonRegistered) return
    emitExec(mapOf(
      "type" to "button_available",
      "executionId" to executionId,
      "available" to (!suspended && internalVariables.canPressScriptButton()),
    ))
  }
  private val rng = Random.Default

  private class ReturnSignal(val value: Int) : RuntimeException()
  private class CancelSignal : RuntimeException()
  private class RestartSignal : RuntimeException()
  private class ButtonPromptFailure(message: String) : RuntimeException(message)

  private var totalSteps = 0
  private var completedSteps = 0
  private var determinateProgress = false
  private var currentLine: Int? = null
  private var nextWaitId = 0
  private val timing = TimingController(delayMultiplier) { log.log("ducky", it) }

  fun execute(script: String) {
    manager.setScriptJitter(internalVariables::jitterActive, internalVariables::interKeyDelayMs)
    try {
      var restarts = 0
      while (true) {
        try {
          executeOnce(script)
          return
        } catch (_: RestartSignal) {
          restarts++
          if (restarts > MAX_PAYLOAD_RESTARTS) {
            log.logError("ducky", "RESTART_PAYLOAD limit reached ($MAX_PAYLOAD_RESTARTS)")
            throw IllegalStateException("RESTART_PAYLOAD limit reached")
          }
          log.log("ducky", "RESTART_PAYLOAD (restart $restarts)")
          resetForRestart()
        }
      }
    } finally {
      manager.setScriptJitter(null, null)
      manager.setExfilReflectionEnabled(false)
    }
  }

  private fun resetForRestart() {
    globalVariables.clear()
    globalVariables["$?"] = 0
    localScopes.clear()
    functions.clear()
    heldKeyCodes.clear()
    heldModifierMask = 0
    heldMouseButtonsMask = 0
    injectedModifierMask = 0
    defaultDelay = 0
    defaultStringDelay = 0
    pendingStringDelay = null
    scriptButtonRegistered = false
    buttonBody = null
    callDepth = 0
    currentLine = null
    internalVariables.resetForRestart()
    try {
      manager.writeKeyboardReport(0, emptyList())
      manager.sendMouseReport(0, 0, 0, 0)
    } catch (_: Throwable) {
      // The session may have been disarmed while restarting; the next
      // command reports the real HID state.
    }
  }

  private fun executeOnce(script: String) {
    if (!globalVariables.containsKey("$?")) globalVariables["$?"] = 0
    manager.resetScriptConfigurationCount()
    val parser = DuckyScriptParser()
    val commands = parser.parse(script)
    defaultDelay = 0
    defaultStringDelay = 0
    pendingStringDelay = null

    val processed = preprocessCommands(commands)
    totalSteps = processed.count { isExecutable(it.type) }.coerceAtLeast(1)
    completedSteps = 0
    determinateProgress = !parser.readsButtonPress && processed.all {
      it.type == CommandType.STRING || it.type == CommandType.STRINGLN ||
        it.type == CommandType.DELAY || it.type == CommandType.REM ||
        it.type == CommandType.KEY || it.type == CommandType.ENTER
    }

    emitExec(
      mapOf(
        "type" to "start",
        "executionId" to executionId,
        "total" to totalSteps,
        "completed" to completedSteps,
        "progress" to 0.0,
        "progressDeterminate" to determinateProgress,
        "message" to "Starting",
        "timestampMs" to System.currentTimeMillis(),
      )
    )

    log.log("ducky", "=== Starting execution of ${commands.size} commands ===")

    try {
      if (parser.readsButtonPress) registerScriptButton()
      executeRange(processed, 0, processed.size)
      internalVariables.closeScriptButtonInput()
      updateScriptButton()
      throwIfCancelled()
      runPendingButtonCallback()
      throwIfCancelled()
    } catch (e: CancelSignal) {
      val inputReleased = manager.releaseHeldInputBestEffort()
      emitExec(
        mapOf(
          "type" to "done",
          "executionId" to executionId,
          "success" to false,
          "cancelled" to true,
          "inputReleased" to inputReleased,
          "total" to totalSteps,
          "completed" to completedSteps,
          "progress" to currentProgress(),
          "message" to "Cancelled",
          "timestampMs" to System.currentTimeMillis(),
        )
      )
      throw IllegalStateException("Execution cancelled")
    } catch (e: ReturnSignal) {
      setVar("$?", e.value)
    } catch (_: StopPayloadSignal) {
      setExitCode(0)
    } catch (e: RestartSignal) {
      throw e
    } catch (e: Exception) {
      log.logError("ducky", "Execution failed: ${e.message}")
      val inputReleased = manager.releaseHeldInputBestEffort()
      emitExec(
        mapOf(
          "type" to "error",
          "executionId" to executionId,
          "message" to (e.message ?: "Execution failed"),
          "error_code" to ((e as? GadgetManager.HidWriteException)?.errorCode),
          "inputReleased" to inputReleased,
          "lineNumber" to currentLine,
          "total" to totalSteps,
          "completed" to completedSteps,
          "progress" to currentProgress(),
          "timestampMs" to System.currentTimeMillis(),
        )
      )
      throw e
    } finally {
      internalVariables.closeScriptButtonInput()
    }

    val inputReleased = manager.releaseHeldInputBestEffort()
    if (inputReleased) {
      log.log("ducky", "=== Execution complete ===")
    } else {
      log.logError("ducky", "Execution ended with input release unconfirmed")
    }

    emitExec(
      mapOf(
        "type" to "done",
        "executionId" to executionId,
        "success" to inputReleased,
        "cancelled" to false,
        "inputReleased" to inputReleased,
        "error_code" to if (inputReleased) null else "INPUT_RELEASE_UNCONFIRMED",
        "total" to totalSteps,
        "completed" to completedSteps,
        "progress" to if (inputReleased) 1.0 else currentProgress(),
        "message" to if (inputReleased) "Completed" else "Input release could not be confirmed",
        "timestampMs" to System.currentTimeMillis(),
      )
    )
  }

  private fun preprocessCommands(commands: List<DuckyCommand>): List<DuckyCommand> {
    val stream = mutableListOf<DuckyCommand>()
    var i = 0
    while (i < commands.size) {
      val cmd = commands[i]
      if (cmd.type == CommandType.FUNCTION) {
        val funcName = cmd.args.firstOrNull() ?: ""
        val funcArgs = if (cmd.args.size > 1) cmd.args.drop(1) else emptyList()
        val funcBody = mutableListOf<DuckyCommand>()
        i++
        while (i < commands.size && commands[i].type != CommandType.END_FUNCTION) {
          funcBody.add(commands[i])
          i++
        }
        require(i < commands.size) { "Line ${cmd.lineNumber}: missing END_FUNCTION" }
        functions[funcName] = FunctionDef(funcArgs, expandRepeatCommands(funcBody))
        i++ // skip END_FUNCTION
        continue
      }
      stream.add(cmd)
      i++
    }
    return expandRepeatCommands(stream)
  }

  private fun executeRange(commands: List<DuckyCommand>, start: Int, endExclusive: Int) {
    var i = start
    while (i < endExclusive) {
      throwIfCancelled()
      runPendingButtonCallback()
      val parseSpeed = internalVariables.read("\$_PAYLOAD_PARSE_SPEED") ?: 0
      if (parseSpeed > 0) {
        sleepMsCancellable(parseSpeed.coerceAtMost(20).toLong(), "Parse speed")
      }

      val cmd = commands[i]
      when (cmd.type) {
        CommandType.BUTTON_DEF -> {
          val end = endButtonIndex(commands, i, endExclusive)
          buttonBody = commands.subList(i + 1, end)
          internalVariables.defineButtonCallback()
          registerScriptButton()
          i = end + 1
          continue
        }
        CommandType.IF -> {
          val endIf = findMatchingEndIf(commands, i, endExclusive)
          executeIfChain(commands, i, endIf)
          i = endIf + 1
          continue
        }

        CommandType.WHILE -> {
          val endWhile = findMatchingEndWhile(commands, i, endExclusive)
          val condition = normalizeCondition(cmd.args.firstOrNull() ?: "")
          while (true) {
            throwIfCancelled()
            runPendingButtonCallback()
            if (!evaluateCondition(condition, cmd.lineNumber)) break
            executeRange(commands, i + 1, endWhile)
          }
          i = endWhile + 1
          continue
        }

        CommandType.TRY -> {
          val (catchIndex, endTry) = findMatchingEndTry(commands, i, endExclusive)
          try {
            val tryEnd = catchIndex ?: endTry
            executeRange(commands, i + 1, tryEnd)
          } catch (e: CancelSignal) {
            throw e
          } catch (e: ButtonPromptFailure) {
            throw e
          } catch (e: ReturnSignal) {
            throw e
          } catch (e: StopPayloadSignal) {
            throw e
          } catch (e: RestartSignal) {
            throw e
          } catch (e: Exception) {
            if (catchIndex != null) {
              executeRange(commands, catchIndex + 1, endTry)
            } else {
              throw e
            }
          }
          i = endTry + 1
          continue
        }

        CommandType.ELSE_IF,
        CommandType.ELSE,
        CommandType.END_IF,
        CommandType.END_WHILE,
        CommandType.END_FUNCTION,
        CommandType.CATCH,
        CommandType.END_TRY -> {
          i++
          continue
        }

        else -> {
          currentLine = cmd.lineNumber
          if (!determinateProgress && isExecutable(cmd.type)) {
            emitExec(mapOf("type" to "phase", "executionId" to executionId, "lineNumber" to cmd.lineNumber))
          }
          if (requiresHost(cmd.type)) {
            if (!manager.isHostConnected()) {
              val ok = waitForPredicateCancellable(10_000L, "Waiting for USB host") { manager.isHostConnected() }
              if (!ok) {
                throw GadgetManager.HidWriteException("HOST_DISCONNECTED", "Host not connected")
              }
            }
          }
          throwIfCancelled()
          val stepMessage = executeCommand(cmd)
          throwIfCancelled()
          markStep(cmd, stepMessage)
          if (defaultDelay > 0) {
            sleepMsCancellable(timing.scaleMs(defaultDelay).toLong(), "Default script pause")
          }
        }
      }
      i++
    }
  }

  private fun throwIfCancelled() {
    if (shouldCancel()) throw CancelSignal()
  }

  private fun runPendingButtonCallback() {
    val body = buttonBody ?: return
    if (!internalVariables.beginPendingButtonCallback()) return
    val interruptedLine = currentLine
    updateScriptButton()
    try {
      executeRange(body, 0, body.size)
    } catch (r: ReturnSignal) {
      setExitCode(r.value)
    } finally {
      internalVariables.finishButtonCallback()
    }
    currentLine = interruptedLine
    updateScriptButton()
  }

  private fun reportWait(
    message: String,
    waitMs: Long? = null,
    promptId: String? = null,
    condition: Boolean = false,
    waitId: Int? = null,
  ) {
    emitExec(mapOf(
      "type" to "wait",
      "executionId" to executionId,
      "lineNumber" to currentLine,
      "message" to message,
      "waitMs" to waitMs,
      "waitKind" to if (condition) "condition" else "duration",
      "promptId" to promptId,
      "waitId" to waitId,
    ))
  }

  private inline fun withReportedWait(
    label: String,
    durationMs: Long,
    condition: Boolean = false,
    wait: () -> Boolean,
  ): Boolean {
    val waitId = ++nextWaitId
    val line = currentLine
    reportWait(label, durationMs, condition = condition, waitId = waitId)
    var resumed = false
    try {
      resumed = wait()
      return resumed
    } finally {
      emitExec(mapOf(
        "type" to "wait_end",
        "executionId" to executionId,
        "lineNumber" to line,
        "waitId" to waitId,
        "resumed" to resumed,
      ))
    }
  }

  private fun sleepMsCancellable(totalMs: Long, label: String, dispatchButton: Boolean = true) {
    if (totalMs <= 0L) return
    if (totalMs >= 1000L) {
      withReportedWait(label, totalMs) {
        sleepUntilCancellable(totalMs, dispatchButton)
        true
      }
    } else {
      sleepUntilCancellable(totalMs, dispatchButton)
    }
  }

  private fun sleepUntilCancellable(totalMs: Long, dispatchButton: Boolean) {
    val deadline = android.os.SystemClock.elapsedRealtime() + totalMs
    while (true) {
      throwIfCancelled()
      if (dispatchButton) runPendingButtonCallback()
      val remaining = deadline - android.os.SystemClock.elapsedRealtime()
      if (remaining <= 0L) break
      Thread.sleep(minOf(cancelPollMs, remaining))
    }
    throwIfCancelled()
  }

  private fun waitForPredicateCancellable(
    timeoutMs: Long,
    label: String,
    pollMs: Long = 200L,
    predicate: () -> Boolean,
  ): Boolean {
    if (predicate()) return true
    val timeout = timeoutMs.coerceAtLeast(0L)
    if (timeout == 0L) return predicate()

    return withReportedWait(label, timeout, condition = true) {
      val deadline = android.os.SystemClock.elapsedRealtime() + timeout
      while (true) {
        throwIfCancelled()
        runPendingButtonCallback()
        val remaining = deadline - android.os.SystemClock.elapsedRealtime()
        if (remaining <= 0L) break
        Thread.sleep(minOf(pollMs.coerceAtLeast(50L), remaining))
        if (predicate()) return@withReportedWait true
      }
      throwIfCancelled()
      predicate()
    }
  }

  private fun waitForStorageActivity() {
    if (!manager.isAttackModeStorageActive()) {
      throw IllegalStateException("WAIT_FOR_STORAGE_ACTIVITY requires ATTACKMODE STORAGE")
    }
    val start = manager.storageImageStamp()
    val observed = waitForPredicateCancellable(600_000L, "Waiting for storage activity") {
      !manager.isAttackModeStorageActive() || manager.storageImageStamp() != start
    }
    if (!observed) log.log("storage", "No storage activity detected before the wait limit")
  }

  private fun waitForStorageInactivity() {
    if (!manager.isAttackModeStorageActive()) {
      log.log("storage", "WAIT_FOR_STORAGE_INACTIVITY returns immediately without STORAGE mode")
      return
    }
    val timeout = internalVariables.storageActivityTimeoutMs().coerceAtLeast(0)
    var lastStamp = manager.storageImageStamp()
    var lastChange = android.os.SystemClock.elapsedRealtime()
    while (true) {
      throwIfCancelled()
      runPendingButtonCallback()
      val now = android.os.SystemClock.elapsedRealtime()
      val stamp = manager.storageImageStamp()
      if (stamp != lastStamp) {
        lastStamp = stamp
        lastChange = now
      }
      if (now - lastChange >= timeout) return
      Thread.sleep(100)
    }
  }

  private fun markStep(cmd: DuckyCommand, stepMessage: String?) {
    if (!isExecutable(cmd.type)) return
    completedSteps++
    emitExec(
      mapOf(
        "type" to "step",
        "executionId" to executionId,
        "total" to totalSteps,
        "completed" to completedSteps,
        "progress" to currentProgress(),
        "lineNumber" to cmd.lineNumber,
        "command" to cmd.type.name,
        "message" to (stepMessage ?: describeCommand(cmd)),
        "timestampMs" to System.currentTimeMillis(),
      )
    )
  }

  private fun currentProgress(): Double {
    if (completedSteps >= totalSteps) return 0.99
    val ratio = completedSteps.toDouble() / totalSteps.toDouble()
    return (ratio * 0.99).coerceIn(0.0, 0.99)
  }

  private fun describeCommand(cmd: DuckyCommand): String {
    return when (cmd.type) {
      CommandType.STRING -> {
        val t = cmd.args.getOrNull(0) ?: ""
        "STRING (${t.length} chars)"
      }
      CommandType.STRINGLN -> {
        val t = cmd.args.getOrNull(0) ?: ""
        "STRINGLN (${t.length} chars)"
      }
      CommandType.STRING_DELAY -> {
        val d = timing.scaleMs(cmd.args.getOrNull(0)?.toIntOrNull() ?: 0, reportClamp = false)
        val t = cmd.args.getOrNull(1)
        if (t == null) {
          "STRING_DELAY ${d}ms per char (one shot)"
        } else {
          "STRING_DELAY ${d}ms per char (${t.length} chars)"
        }
      }
      CommandType.DEFAULT_STRING_DELAY -> "DEFAULT_STRING_DELAY ${cmd.args.firstOrNull() ?: "0"}ms per char"
      CommandType.DEFAULTDELAY,
      CommandType.DEFAULT_DELAY -> "DEFAULT_DELAY ${timing.scaleMs(defaultDelay, reportClamp = false)}ms"
      CommandType.MODIFIER_COMBO -> "COMBO ${cmd.args.getOrNull(0) ?: ""}".trim()
      CommandType.MOUSE_CLICK -> "MOUSE CLICK ${cmd.args.joinToString(" ")}".trim()
      CommandType.MOUSE_HOLD -> "MOUSE HOLD ${cmd.args.joinToString(" ")}".trim()
      CommandType.MOUSE_DRAG -> "MOUSE DRAG ${cmd.args.joinToString(" ")}".trim()
      CommandType.MOUSE_MOVE -> "MOUSE MOVE ${cmd.args.joinToString(" ")}".trim()
      CommandType.MOUSE_SCROLL -> "MOUSE SCROLL ${cmd.args.joinToString(" ")}".trim()
      CommandType.SLEEP_UNTIL -> "SLEEP_UNTIL ${cmd.args.joinToString(" ")}".trim()
      CommandType.WAIT_FOR -> "WAIT_FOR ${cmd.args.joinToString(" ")}".trim()
      else -> cmd.type.name
    }
  }

  private fun isExecutable(t: CommandType): Boolean {
    return when (t) {
      CommandType.IF,
      CommandType.WHILE,
      CommandType.ELSE_IF,
      CommandType.ELSE,
      CommandType.END_IF,
      CommandType.END_WHILE,
      CommandType.FUNCTION,
      CommandType.END_FUNCTION,
      CommandType.REM,
      CommandType.REM_BLOCK_START,
      CommandType.REM_BLOCK_END,
      CommandType.DEFINE,
      CommandType.TRY,
      CommandType.CATCH,
      CommandType.END_TRY,
      CommandType.DEFAULTDELAY,
      CommandType.DEFAULT_DELAY,
      CommandType.DEFAULT_STRING_DELAY -> false
      else -> true
    }
  }

  private fun executeIfChain(commands: List<DuckyCommand>, ifIndex: Int, endIfIndex: Int) {
    data class Branch(val condition: String?, val start: Int, val end: Int)
    val branches = mutableListOf<Branch>()
    var currentCond: String? = normalizeCondition(commands[ifIndex].args.firstOrNull() ?: "")
    var currentStart = ifIndex + 1
    var depth = 0
    var scan = ifIndex + 1
    while (scan < endIfIndex) {
      val t = commands[scan].type
      when (t) {
        CommandType.IF -> depth++
        CommandType.END_IF -> if (depth > 0) depth--
        else -> {}
      }
      if (depth == 0 && (t == CommandType.ELSE_IF || t == CommandType.ELSE)) {
        branches.add(Branch(currentCond, currentStart, scan))
        currentCond = if (t == CommandType.ELSE_IF) normalizeCondition(commands[scan].args.firstOrNull() ?: "") else null
        currentStart = scan + 1
      }
      scan++
    }
    branches.add(Branch(currentCond, currentStart, endIfIndex))
    for (b in branches) {
      if (b.condition == null || evaluateCondition(b.condition, commands[b.start - 1].lineNumber)) {
        executeRange(commands, b.start, b.end)
        break
      }
    }
  }

  private fun findMatchingEndIf(commands: List<DuckyCommand>, start: Int, endExclusive: Int): Int {
    var depth = 1
    var i = start + 1
    while (i < endExclusive) {
      when (commands[i].type) {
        CommandType.IF -> depth++
        CommandType.END_IF -> {
          depth--
          if (depth == 0) return i
        }
        else -> {}
      }
      i++
    }
    return endExclusive - 1
  }

  private fun findMatchingEndWhile(commands: List<DuckyCommand>, start: Int, endExclusive: Int): Int {
    var depth = 1
    var i = start + 1
    while (i < endExclusive) {
      when (commands[i].type) {
        CommandType.WHILE -> depth++
        CommandType.END_WHILE -> {
          depth--
          if (depth == 0) return i
        }
        else -> {}
      }
      i++
    }
    return endExclusive - 1
  }

  private fun findMatchingEndTry(commands: List<DuckyCommand>, start: Int, endExclusive: Int): Pair<Int?, Int> {
    var depth = 1
    var i = start + 1
    var catchIndex: Int? = null
    while (i < endExclusive) {
      when (commands[i].type) {
        CommandType.TRY -> depth++
        CommandType.END_TRY -> {
          depth--
          if (depth == 0) return catchIndex to i
        }
        CommandType.CATCH -> if (depth == 1 && catchIndex == null) catchIndex = i
        else -> {}
      }
      i++
    }
    return catchIndex to (endExclusive - 1)
  }

  private fun requiresHost(t: CommandType): Boolean {
    return when (t) {
      CommandType.STRING,
      CommandType.STRINGLN,
      CommandType.STRING_DELAY,
      CommandType.MODIFIER_COMBO,
      CommandType.KEY,
      CommandType.KEYDOWN,
      CommandType.KEYUP,
      CommandType.HOLD,
      CommandType.RELEASE,
      CommandType.INJECT_MOD,
      CommandType.INJECT_VAR,
      CommandType.KEYCODE,
      CommandType.RAW_KEY_DOWN,
      CommandType.RAW_KEY_UP,
      CommandType.RAW_MOD_DOWN,
      CommandType.RAW_MOD_UP,
      CommandType.RAW_MOD_KEY_DOWN,
      CommandType.RAW_MOD_KEY_UP,
      CommandType.MEDIA_KEY,
      CommandType.GLOBE,
      CommandType.SYSRQ,
      CommandType.ALTCHAR,
      CommandType.ALTSTRING,
      CommandType.MOUSE_CLICK,
      CommandType.MOUSE_HOLD,
      CommandType.MOUSE_DRAG,
      CommandType.MOUSE_MOVE,
      CommandType.MOUSE_SCROLL,
      CommandType.MENU,
      CommandType.ENTER,
      CommandType.ESCAPE,
      CommandType.BACKSPACE,
      CommandType.TAB,
      CommandType.SPACE,
      CommandType.CAPSLOCK,
      CommandType.NUMLOCK,
      CommandType.SCROLLLOCK,
      CommandType.PRINTSCREEN,
      CommandType.PAUSE,
      CommandType.INSERT,
      CommandType.HOME,
      CommandType.PAGEUP,
      CommandType.PAGEDOWN,
      CommandType.DELETE,
      CommandType.END,
      CommandType.UP,
      CommandType.DOWN,
      CommandType.LEFT,
      CommandType.RIGHT,
      CommandType.F1,
      CommandType.F2,
      CommandType.F3,
      CommandType.F4,
      CommandType.F5,
      CommandType.F6,
      CommandType.F7,
      CommandType.F8,
      CommandType.F9,
      CommandType.F10,
      CommandType.F11,
      CommandType.F12,
      CommandType.F13,
      CommandType.F14,
      CommandType.F15,
      CommandType.F16,
      CommandType.F17,
      CommandType.F18,
      CommandType.F19,
      CommandType.F20,
      CommandType.F21,
      CommandType.F22,
      CommandType.F23,
      CommandType.F24,
      CommandType.MEDIA_PLAYPAUSE,
      CommandType.MEDIA_STOP,
      CommandType.MEDIA_PREV,
      CommandType.MEDIA_NEXT,
      CommandType.MEDIA_VOLUMEUP,
      CommandType.MEDIA_VOLUMEDOWN,
      CommandType.MEDIA_MUTE,
      CommandType.NUMPAD_0,
      CommandType.NUMPAD_1,
      CommandType.NUMPAD_2,
      CommandType.NUMPAD_3,
      CommandType.NUMPAD_4,
      CommandType.NUMPAD_5,
      CommandType.NUMPAD_6,
      CommandType.NUMPAD_7,
      CommandType.NUMPAD_8,
      CommandType.NUMPAD_9,
      CommandType.NUMPAD_PLUS,
      CommandType.NUMPAD_MINUS,
      CommandType.NUMPAD_MULTIPLY,
      CommandType.NUMPAD_DIVIDE,
      CommandType.NUMPAD_ENTER,
      CommandType.NUMPAD_PERIOD -> true
      else -> false
    }
  }

  private fun normalizeCondition(raw: String): String {
    var s = raw.trim()
    if (s.isEmpty()) return "FALSE"
    s = stripOuterParensIfWhole(s)
    return s
  }

  private fun computeSleepUntilMs(arg: String): Int {
    val trimmed = arg.trim()
    if (trimmed.isEmpty()) return 0
    if (trimmed.all { it.isDigit() }) {
      val v = trimmed.toLongOrNull() ?: return 0
      val ms = if (trimmed.length >= 10) {
        v - System.currentTimeMillis()
      } else {
        v
      }
      return ms.coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    val now = Calendar.getInstance()
    val parts = trimmed.split(":")
    val h = parts.getOrNull(0)?.toIntOrNull()
    val m = parts.getOrNull(1)?.toIntOrNull()
    val s = parts.getOrNull(2)?.toIntOrNull() ?: 0
    if (h == null || m == null) return 0

    val target = Calendar.getInstance().apply {
      timeInMillis = now.timeInMillis
      set(Calendar.HOUR_OF_DAY, h)
      set(Calendar.MINUTE, m)
      set(Calendar.SECOND, s)
      set(Calendar.MILLISECOND, 0)
    }

    if (target.before(now) || target == now) {
      target.add(Calendar.DAY_OF_MONTH, 1)
    }
    val duration = target.timeInMillis - now.timeInMillis
    return duration.coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
  }

  private fun stripOuterParensIfWhole(s: String): String {
    val t = s.trim()
    if (t.length < 2) return t
    if (t.first() != '(' || t.last() != ')') return t
    var depth = 0
    for (i in t.indices) {
      when (t[i]) {
        '(' -> depth++
        ')' -> depth--
      }
      if (depth == 0 && i != t.lastIndex) return t
      if (depth < 0) return t
    }
    if (depth != 0) return t
    return t.substring(1, t.lastIndex).trim()
  }

  private fun evaluateCondition(condition: String, lineNumber: Int): Boolean {
    currentLine = lineNumber
    return evaluate(condition) != 0
  }

  private fun clampU16(v: Int): Int = v.coerceIn(0, 65535)

  private fun setExitCode(v: Int) {
    setVar("$?", v)
  }

  private fun randomFrom(chars: String, count: Int): String {
    val n = count.coerceAtLeast(1)
    val sb = StringBuilder(n)
    repeat(n) {
      val idx = rng.nextInt(chars.length)
      sb.append(chars[idx])
    }
    return sb.toString()
  }

  private fun managerSendMediaKey(code: String): Boolean {
    val c = code.uppercase(Locale.US)
    val sent = manager.sendMediaKey(c)
    if (!sent) log.log("media", "Media key unavailable: $c")
    return sent
  }

  private fun executeCommand(cmd: DuckyCommand): String? {
    when (cmd.type) {
      CommandType.STRING -> {
        val text = expandTextVariables(cmd.args.getOrNull(0) ?: "")
        val delay = consumeStringDelay()
        if (text.isNotEmpty()) manager.typeString(text, delay, activeModifierMask(), extraKeys = heldKeyCodes.toList(), shouldCancel = shouldCancel)
        setExitCode(0)
      }

      CommandType.STRINGLN -> {
        val text = expandTextVariables(cmd.args.getOrNull(0) ?: "")
        val delay = consumeStringDelay()
        manager.typeString(text, delay, activeModifierMask(), extraKeys = heldKeyCodes.toList(), shouldCancel = shouldCancel)
        throwIfCancelled()
        sendKeyWithInjectedMods("ENTER")
        setExitCode(0)
      }

      CommandType.STRING_DELAY -> {
        val delayMs = cmd.args.getOrNull(0)?.toIntOrNull() ?: 0
        val adjustedDelayMs = timing.scaleMs(delayMs)
        val text = cmd.args.getOrNull(1)?.let(::expandTextVariables)
        if (text == null) {
          pendingStringDelay = adjustedDelayMs
        } else {
          manager.typeString(text, adjustedDelayMs, activeModifierMask(), extraKeys = heldKeyCodes.toList(), shouldCancel = shouldCancel)
        }
        setExitCode(0)
      }

      CommandType.DEFAULT_STRING_DELAY -> {
        defaultStringDelay = timing.scaleMs(evaluate(cmd.args.first()))
        setExitCode(0)
      }

      CommandType.DELAY -> {
        val delayMs = timing.scaleMs(evaluate(cmd.args.first()))
        sleepMsCancellable(delayMs.toLong(), "Script pause")
        setExitCode(0)
        return "DELAY ${delayMs}ms"
      }

      CommandType.DETECT_OS -> {
        // The reference OS detection extension re-enumerates the gadget before
        // it reads the host's probe traffic. Do the same so a payload that
        // calls DETECT_OS() on an already-warm link still gets a fresh
        // classification instead of a stale or UNKNOWN result. Over Bluetooth
        // the link must stay up: the classifier fingerprints the GATT client
        // that is already connected, so ATTACKMODE OFF/HID is not used.
        if (!manager.isBleTransportActive() &&
          manager.getStatusSnapshot().hostOsDetectionAvailable
        ) {
          try {
            if (manager.setAttackModeDetached(true)) {
              sleepMsCancellable(800L, "Re-enumerating USB for OS detection")
            }
          } finally {
            manager.setAttackModeDetached(false)
          }
        }
        waitForPredicateCancellable(10_000L, "Detecting host OS") { !manager.isScriptHostOsPending() }
        setExitCode(0)
      }

      CommandType.WAIT_FOR_BUTTON_PRESS -> {
        if (!canShowButtonPrompt) {
          throw ButtonPromptFailure("WAIT_FOR_BUTTON_PRESS requires a run started in the TapDucky app")
        }
        val prompt = manager.beginButtonPrompt(executionId, internalVariables)
          ?: throw ButtonPromptFailure("Continue requires an active connection to the TapDucky app")
        updateScriptButton(suspended = true)
        try {
          sleepMsCancellable(prompt.cooldownMs, "Button cooldown", dispatchButton = false)
          throwIfCancelled()
          reportWait("Waiting for you to press Continue", promptId = prompt.id)
          val confirmedAtMs = prompt.awaitConfirmation()
          throwIfCancelled()
          internalVariables.recordButtonPress(checkNotNull(confirmedAtMs))
          setExitCode(0)
        } finally {
          manager.endButtonPrompt(prompt.id)
        }
        emitExec(mapOf("type" to "button_resumed", "executionId" to executionId, "promptId" to prompt.id))
        updateScriptButton()
      }

      CommandType.ENABLE_BUTTON, CommandType.DISABLE_BUTTON -> {
        setVar(DuckyScriptVariables.BUTTON_ENABLED, if (cmd.type == CommandType.ENABLE_BUTTON) 1 else 0)
        setExitCode(0)
      }

      CommandType.STOP_PAYLOAD -> throw StopPayloadSignal()

      CommandType.LED_OFF, CommandType.LED_R, CommandType.LED_G -> {
        if (cmd.type == CommandType.LED_OFF) {
          setVar(DuckyScriptVariables.SYSTEM_LEDS_ENABLED, 0)
          setVar(DuckyScriptVariables.INJECTING_LEDS_ENABLED, 0)
        }
        val color = when (cmd.type) {
          CommandType.LED_R -> "red"
          CommandType.LED_G -> "green"
          else -> "off"
        }
        emitExec(mapOf("type" to "script_indicator", "executionId" to executionId, "color" to color))
        setExitCode(0)
      }

      CommandType.SLEEP_UNTIL -> {
        val arg = cmd.args.firstOrNull().orEmpty()
        val ms = computeSleepUntilMs(arg)
        val relative = arg.trim().let { it.length < 10 && it.all(Char::isDigit) }
        val durationMs = if (relative) timing.scaleMs(ms) else ms
        sleepMsCancellable(durationMs.toLong(), "Scheduled wait")
        setExitCode(0)
      }

      CommandType.WAIT_FOR -> {
        val target = cmd.args.firstOrNull()?.uppercase(Locale.US) ?: ""
        val timeoutMs = cmd.args.getOrNull(1)?.toIntOrNull() ?: 15000
        val label = "Waiting for $target"
        val ok = when (target) {
          "HOST_CONNECTED", "HOST" -> waitForPredicateCancellable(timeoutMs.toLong(), label) { manager.isHostConnected() }
          "UDC_CONFIGURED", "UDC" -> waitForPredicateCancellable(timeoutMs.toLong(), label) { manager.isUdcConfigured() }
          "KEYBOARD_READY", "KBD_READY" -> waitForPredicateCancellable(timeoutMs.toLong(), label) { manager.isKeyboardWriterReady() }
          "MOUSE_READY" -> waitForPredicateCancellable(timeoutMs.toLong(), label) { manager.isMouseWriterReady() }
          "SESSION_ARMED", "ACTIVE" -> waitForPredicateCancellable(timeoutMs.toLong(), label) { manager.isActive() }
          "" -> true
          else -> throw IllegalArgumentException("WAIT_FOR unsupported target: $target")
        }
        if (!ok) {
          throw GadgetManager.HidWriteException("WAIT_FOR_TIMEOUT", "WAIT_FOR $target timed out")
        }
        setExitCode(0)
      }

      CommandType.DEFAULTDELAY,
      CommandType.DEFAULT_DELAY -> {
        defaultDelay = evaluate(cmd.args.first())
        setExitCode(0)
      }

      CommandType.HOLD -> {
        val key = cmd.args.firstOrNull() ?: ""
        applyHoldRelease(key, isHold = true)
        setExitCode(0)
      }

      CommandType.RELEASE -> {
        val key = cmd.args.firstOrNull() ?: ""
        applyHoldRelease(key, isHold = false)
        setExitCode(0)
      }

      CommandType.KEYDOWN -> {
        val key = cmd.args.firstOrNull() ?: ""
        applyHoldRelease(key, isHold = true)
        setExitCode(0)
      }

      CommandType.KEYUP -> {
        val key = cmd.args.firstOrNull() ?: ""
        applyHoldRelease(key, isHold = false)
        setExitCode(0)
      }

      CommandType.INJECT_MOD -> {
        val tokens = cmd.args
        val joined = tokens.joinToString(" ").trim()
        val previousMask = activeModifierMask()
        injectedModifierMask = when (joined.uppercase(Locale.US)) {
          "", "CLEAR", "NONE", "OFF", "0" -> 0
          else -> parseModifierMask(tokens)
        }
        if (activeModifierMask() != previousMask) {
          manager.writeKeyboardReport(activeModifierMask(), heldKeyCodes.toList())
        }
        setExitCode(0)
      }

      CommandType.INJECT_VAR -> {
        val stroke = decodeDuckyKeyStroke(evaluate(cmd.args.first()))
        sendKeyWithInjectedMods(stroke.keyCode, stroke.modifiers)
        setExitCode(0)
      }

      CommandType.KEYCODE -> {
        val packed = evaluate(cmd.args.first()) and 0xFFFF
        val mods = (packed ushr 8) and 0xFF
        val usage = packed and 0xFF
        val held = injectedModifierMask or heldModifierMask
        if (usage == 0) {
          manager.writeKeyboardReport(mods or held, heldKeyCodes.toList())
          manager.writeKeyboardReport(held, heldKeyCodes.toList())
        } else {
          manager.writeKeyboardTapWithMods(
            mods or held,
            usage,
            heldModifiers = held,
            extraKeys = heldKeyCodes.toList(),
          )
        }
        setExitCode(0)
      }

      CommandType.RAW_KEY_DOWN -> {
        val usage = evaluate(cmd.args.first()) and 0xFF
        if (usage != 0) {
          heldKeyCodes.add(usage)
          manager.writeKeyboardReport(activeModifierMask(), heldKeyCodes.toList())
        }
        setExitCode(0)
      }

      CommandType.RAW_KEY_UP -> {
        val usage = evaluate(cmd.args.first()) and 0xFF
        if (usage != 0 && heldKeyCodes.remove(usage)) {
          manager.writeKeyboardReport(activeModifierMask(), heldKeyCodes.toList())
        }
        setExitCode(0)
      }

      CommandType.RAW_MOD_DOWN -> {
        heldModifierMask = heldModifierMask or (evaluate(cmd.args.first()) and 0xFF)
        manager.writeKeyboardReport(activeModifierMask(), heldKeyCodes.toList())
        setExitCode(0)
      }

      CommandType.RAW_MOD_UP -> {
        heldModifierMask = heldModifierMask and (evaluate(cmd.args.first()) and 0xFF).inv()
        manager.writeKeyboardReport(activeModifierMask(), heldKeyCodes.toList())
        setExitCode(0)
      }

      CommandType.RAW_MOD_KEY_DOWN -> {
        val mods = evaluate(cmd.args.getOrNull(0) ?: "0") and 0xFF
        val usage = evaluate(cmd.args.getOrNull(1) ?: "0") and 0xFF
        heldModifierMask = heldModifierMask or mods
        manager.writeKeyboardReport(activeModifierMask(), heldKeyCodes.toList())
        if (usage != 0) {
          heldKeyCodes.add(usage)
          manager.writeKeyboardReport(activeModifierMask(), heldKeyCodes.toList())
        }
        setExitCode(0)
      }

      CommandType.RAW_MOD_KEY_UP -> {
        val mods = evaluate(cmd.args.getOrNull(0) ?: "0") and 0xFF
        val usage = evaluate(cmd.args.getOrNull(1) ?: "0") and 0xFF
        if (usage != 0) heldKeyCodes.remove(usage)
        manager.writeKeyboardReport(activeModifierMask(), heldKeyCodes.toList())
        heldModifierMask = heldModifierMask and mods.inv()
        manager.writeKeyboardReport(activeModifierMask(), heldKeyCodes.toList())
        setExitCode(0)
      }

      CommandType.MEDIA_KEY -> {
        managerSendMediaKey(cmd.args.firstOrNull() ?: "")
        setExitCode(0)
      }

      CommandType.GLOBE -> {
        val key = cmd.args.joinToString(" ").trim()
        manager.writeConsumerReport(GLOBE_CONSUMER_USAGE)
        try {
          executeModifierCombo(key)
        } finally {
          manager.writeConsumerReport(0)
        }
        setExitCode(0)
      }

      CommandType.SYSRQ -> {
        val key = cmd.args.joinToString(" ").trim().uppercase(Locale.US)
        val keyCode = HidSpec.keyCodeFor(key)
        val held = injectedModifierMask or heldModifierMask
        val printScreen = HidSpec.keyCodeFor("PRINTSCREEN") ?: 0x46
        if (keyCode == null) {
          log.logError("ducky", "SYSRQ unknown key '$key'")
        } else {
          manager.writeKeyboardReport(HidSpec.MOD_LEFT_ALT or held, heldKeyCodes.toList())
          manager.writeKeyboardReport(HidSpec.MOD_LEFT_ALT or held, (heldKeyCodes + printScreen).toList())
          manager.writeKeyboardReport(
            HidSpec.MOD_LEFT_ALT or held,
            (heldKeyCodes + printScreen + keyCode).toList(),
          )
        }
        // SYSRQ releases every hold, including the virtual PrintScreen.
        heldKeyCodes.clear()
        heldModifierMask = 0
        heldMouseButtonsMask = 0
        manager.writeKeyboardReport(injectedModifierMask, emptyList())
        manager.sendMouseReport(0, 0, 0, 0)
        setExitCode(0)
      }

      CommandType.ALTCHAR -> {
        ensureNumLock()
        altChar(cmd.args.firstOrNull().orEmpty())
        setExitCode(0)
      }

      CommandType.ALTSTRING -> {
        ensureNumLock()
        altString(expandTextVariables(cmd.args.firstOrNull().orEmpty()))
        setExitCode(0)
      }

      CommandType.DUCKY_LANG -> {
        val code = cmd.args.firstOrNull().orEmpty()
        val layout = duckyLanguageLayout(code)
        manager.setKeyboardLayout(layout)
        log.log("ducky", "DUCKY_LANG $code -> ${KeyboardLayout.getLayoutName(layout)}")
        setExitCode(0)
      }

      CommandType.EXFIL -> {
        // No /ext loot file on Android; append to the app-private loot.bin
        // and surface the value in the run log.
        val value = clampU16(evaluate(cmd.args.first()))
        manager.appendExfil(value)
        setExitCode(0)
      }

      CommandType.EXFIL_DELAY -> {
        setExitCode(0)
      }

      CommandType.IDENTITY -> {
        log.log("ducky", "Identity line ${cmd.args.joinToString(" ")} (applied by gadget profile)")
        setExitCode(0)
      }

      CommandType.SAVE_ATTACKMODE -> {
        if (!manager.saveAttackMode()) {
          log.log("attackmode", "SAVE_ATTACKMODE could not read the current USB state")
        }
        setExitCode(0)
      }

      CommandType.RESTORE_ATTACKMODE -> {
        if (!manager.restoreAttackMode()) {
          log.log("attackmode", "RESTORE_ATTACKMODE has no saved USB state to apply")
        }
        setExitCode(0)
      }

      CommandType.STORAGE_WAIT -> {
        if (cmd.args.firstOrNull() == "inactivity") {
          waitForStorageInactivity()
        } else {
          waitForStorageActivity()
        }
        setExitCode(0)
      }

      CommandType.SAVE_LOCK_STATE -> {
        manager.saveHostLockState()
        setExitCode(0)
      }

      CommandType.RESTORE_LOCK_STATE -> {
        manager.restoreHostLockState()
        setExitCode(0)
      }

      CommandType.WAIT_FOR_LOCK_STATE -> {
        waitForLockState(cmd.args.firstOrNull().orEmpty())
        setExitCode(0)
      }

      CommandType.HIDE_PAYLOAD, CommandType.RESTORE_PAYLOAD -> {
        log.log("ducky", "${cmd.type.name} is app-managed and has no USB storage effect")
        setExitCode(0)
      }

      CommandType.RESTART_PAYLOAD -> throw RestartSignal()

      CommandType.RESET_INPUT -> {
        heldKeyCodes.clear()
        heldModifierMask = 0
        heldMouseButtonsMask = 0
        injectedModifierMask = 0
        manager.writeKeyboardReport(0, emptyList())
        manager.sendMouseReport(0, 0, 0, 0)
        setExitCode(0)
      }

      CommandType.SYSTEM_LEDS -> {
        setVar(DuckyScriptVariables.SYSTEM_LEDS_ENABLED, (cmd.args.firstOrNull() ?: "0").toIntOrNull() ?: 0)
        setExitCode(0)
      }

      CommandType.MODIFIER_COMBO -> {
        val line = cmd.args.firstOrNull() ?: ""
        executeModifierCombo(line)
        setExitCode(0)
      }

      CommandType.CALL_FUNCTION -> {
        val name = cmd.args.firstOrNull() ?: ""
        val args = if (cmd.args.size > 1) cmd.args.drop(1) else emptyList()
        callFunction(name, args)
      }

      CommandType.RETURN -> {
        val expr = cmd.args.firstOrNull() ?: "0"
        val value = if (expr.isBlank()) 0 else evaluate(expr)
        throw ReturnSignal(clampU16(value))
      }

      CommandType.VAR -> {
        val varName = cmd.args.getOrNull(0) ?: ""
        val expr = cmd.args.getOrNull(1) ?: "0"
        val value = if (expr.isBlank()) 0 else evaluate(expr)
        setVar(varName, value)
        setExitCode(0)
      }

      CommandType.RANDOM_LOWERCASE_LETTER -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        manager.typeString(randomFrom("abcdefghijklmnopqrstuvwxyz", count), 0, activeModifierMask(), extraKeys = heldKeyCodes.toList(), shouldCancel = shouldCancel)
        setExitCode(0)
      }

      CommandType.RANDOM_UPPERCASE_LETTER -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        manager.typeString(randomFrom("ABCDEFGHIJKLMNOPQRSTUVWXYZ", count), 0, activeModifierMask(), extraKeys = heldKeyCodes.toList(), shouldCancel = shouldCancel)
        setExitCode(0)
      }

      CommandType.RANDOM_LETTER -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        manager.typeString(randomFrom("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ", count), 0, activeModifierMask(), extraKeys = heldKeyCodes.toList(), shouldCancel = shouldCancel)
        setExitCode(0)
      }

      CommandType.RANDOM_NUMBER -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        manager.typeString(randomFrom("0123456789", count), 0, activeModifierMask(), extraKeys = heldKeyCodes.toList(), shouldCancel = shouldCancel)
        setExitCode(0)
      }

      CommandType.RANDOM_SPECIAL -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        manager.typeString(randomFrom("!@#$%^&*()-_=+[]{};:'\",.<>/?\\|`~", count), 0, activeModifierMask(), extraKeys = heldKeyCodes.toList(), shouldCancel = shouldCancel)
        setExitCode(0)
      }

      CommandType.RANDOM_CHAR -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        manager.typeString(randomFrom("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789!@#$%^&*()-_=+[]{};:'\",.<>/?\\|`~", count), 0, activeModifierMask(), extraKeys = heldKeyCodes.toList(), shouldCancel = shouldCancel)
        setExitCode(0)
      }

      CommandType.ATTACKMODE -> {
        val spec = parseAttackModeSpec(cmd.args, cmd.lineNumber)
        if (manager.isBleTransportActive()) {
          if (!manager.applyBleAttackMode(spec)) {
            throw IllegalStateException("ATTACKMODE failed")
          }
        } else if (spec.wantOff) {
          if (!manager.setAttackModeDetached(true)) {
            throw IllegalStateException("ATTACKMODE OFF failed")
          }
        } else {
          val baseline = manager.attackModeBaselineIdentity()
            ?: throw IllegalStateException("ATTACKMODE: the prepared USB identity is unavailable")
          val identity = resolveAttackModeIdentity(
            spec = spec,
            baseline = baseline,
            lineNumber = cmd.lineNumber,
            readVariable = { name -> readUserVariable(name) ?: internalVariables.read(name) },
          )
          if (!manager.applyAttackModeIdentity(identity, spec.wantStorage)) {
            throw IllegalStateException("ATTACKMODE failed")
          }
          if (spec.unsupportedComposite && !spec.wantHid) {
            log.log("attackmode", "Composite ATTACKMODE mode is unavailable; keeping HID")
          }
        }
        setExitCode(0)
      }

      CommandType.MOUSE_CLICK -> {
        val button = cmd.args.getOrNull(0) ?: ""
        val count = cmd.args.getOrNull(1)?.toIntOrNull() ?: 1
        mouseClick(button, count)
        setExitCode(0)
      }

      CommandType.MOUSE_HOLD -> {
        val button = cmd.args.getOrNull(0) ?: ""
        val dx = cmd.args.getOrNull(1)?.toIntOrNull() ?: 0
        val dy = cmd.args.getOrNull(2)?.toIntOrNull() ?: 0
        val count = cmd.args.getOrNull(3)?.toIntOrNull() ?: 1
        mouseHold(button, dx, dy, count)
        setExitCode(0)
      }

      CommandType.MOUSE_DRAG -> {
        val button = cmd.args.getOrNull(0) ?: ""
        val dx = cmd.args.getOrNull(1)?.toIntOrNull() ?: 0
        val dy = cmd.args.getOrNull(2)?.toIntOrNull() ?: 0
        val count = cmd.args.getOrNull(3)?.toIntOrNull() ?: 1
        mouseDrag(button, dx, dy, count)
        setExitCode(0)
      }

      CommandType.MOUSE_MOVE -> {
        val dx = cmd.args.getOrNull(0)?.toIntOrNull() ?: 0
        val dy = cmd.args.getOrNull(1)?.toIntOrNull() ?: 0
        val count = cmd.args.getOrNull(2)?.toIntOrNull() ?: 1
        mouseMove(dx, dy, count)
        setExitCode(0)
      }

      CommandType.MOUSE_SCROLL -> {
        val dir = cmd.args.getOrNull(0) ?: "UP"
        val count = cmd.args.getOrNull(1)?.toIntOrNull() ?: 1
        mouseScroll(dir, count)
        setExitCode(0)
      }

      CommandType.MENU -> { sendKeyWithInjectedMods("MENU"); setExitCode(0) }
      CommandType.ENTER -> { sendKeyWithInjectedMods("ENTER"); setExitCode(0) }
      CommandType.ESCAPE -> { sendKeyWithInjectedMods("ESCAPE"); setExitCode(0) }
      CommandType.BACKSPACE -> { sendKeyWithInjectedMods("BACKSPACE"); setExitCode(0) }
      CommandType.TAB -> { sendKeyWithInjectedMods("TAB"); setExitCode(0) }
      CommandType.SPACE -> { sendKeyWithInjectedMods("SPACE"); setExitCode(0) }
      CommandType.CAPSLOCK -> { sendKeyWithInjectedMods("CAPSLOCK"); setExitCode(0) }
      CommandType.NUMLOCK -> { sendKeyWithInjectedMods("NUMLOCK"); setExitCode(0) }
      CommandType.SCROLLLOCK -> { sendKeyWithInjectedMods("SCROLLLOCK"); setExitCode(0) }
      CommandType.PRINTSCREEN -> { sendKeyWithInjectedMods("PRINTSCREEN"); setExitCode(0) }
      CommandType.PAUSE -> { sendKeyWithInjectedMods("PAUSE"); setExitCode(0) }
      CommandType.INSERT -> { sendKeyWithInjectedMods("INSERT"); setExitCode(0) }
      CommandType.HOME -> { sendKeyWithInjectedMods("HOME"); setExitCode(0) }
      CommandType.PAGEUP -> { sendKeyWithInjectedMods("PAGEUP"); setExitCode(0) }
      CommandType.PAGEDOWN -> { sendKeyWithInjectedMods("PAGEDOWN"); setExitCode(0) }
      CommandType.DELETE -> { sendKeyWithInjectedMods("DELETE"); setExitCode(0) }
      CommandType.END -> { sendKeyWithInjectedMods("END"); setExitCode(0) }
      CommandType.UP -> { sendKeyWithInjectedMods("UP"); setExitCode(0) }
      CommandType.DOWN -> { sendKeyWithInjectedMods("DOWN"); setExitCode(0) }
      CommandType.LEFT -> { sendKeyWithInjectedMods("LEFT"); setExitCode(0) }
      CommandType.RIGHT -> { sendKeyWithInjectedMods("RIGHT"); setExitCode(0) }

      CommandType.F1 -> { sendKeyWithInjectedMods("F1"); setExitCode(0) }
      CommandType.F2 -> { sendKeyWithInjectedMods("F2"); setExitCode(0) }
      CommandType.F3 -> { sendKeyWithInjectedMods("F3"); setExitCode(0) }
      CommandType.F4 -> { sendKeyWithInjectedMods("F4"); setExitCode(0) }
      CommandType.F5 -> { sendKeyWithInjectedMods("F5"); setExitCode(0) }
      CommandType.F6 -> { sendKeyWithInjectedMods("F6"); setExitCode(0) }
      CommandType.F7 -> { sendKeyWithInjectedMods("F7"); setExitCode(0) }
      CommandType.F8 -> { sendKeyWithInjectedMods("F8"); setExitCode(0) }
      CommandType.F9 -> { sendKeyWithInjectedMods("F9"); setExitCode(0) }
      CommandType.F10 -> { sendKeyWithInjectedMods("F10"); setExitCode(0) }
      CommandType.F11 -> { sendKeyWithInjectedMods("F11"); setExitCode(0) }
      CommandType.F12 -> { sendKeyWithInjectedMods("F12"); setExitCode(0) }
      CommandType.F13 -> { sendKeyWithInjectedMods("F13"); setExitCode(0) }
      CommandType.F14 -> { sendKeyWithInjectedMods("F14"); setExitCode(0) }
      CommandType.F15 -> { sendKeyWithInjectedMods("F15"); setExitCode(0) }
      CommandType.F16 -> { sendKeyWithInjectedMods("F16"); setExitCode(0) }
      CommandType.F17 -> { sendKeyWithInjectedMods("F17"); setExitCode(0) }
      CommandType.F18 -> { sendKeyWithInjectedMods("F18"); setExitCode(0) }
      CommandType.F19 -> { sendKeyWithInjectedMods("F19"); setExitCode(0) }
      CommandType.F20 -> { sendKeyWithInjectedMods("F20"); setExitCode(0) }
      CommandType.F21 -> { sendKeyWithInjectedMods("F21"); setExitCode(0) }
      CommandType.F22 -> { sendKeyWithInjectedMods("F22"); setExitCode(0) }
      CommandType.F23 -> { sendKeyWithInjectedMods("F23"); setExitCode(0) }
      CommandType.F24 -> { sendKeyWithInjectedMods("F24"); setExitCode(0) }

      CommandType.MEDIA_PLAYPAUSE -> { managerSendMediaKey("PLAYPAUSE"); setExitCode(0) }
      CommandType.MEDIA_STOP -> { managerSendMediaKey("STOP"); setExitCode(0) }
      CommandType.MEDIA_PREV -> { managerSendMediaKey("PREVIOUSSONG"); setExitCode(0) }
      CommandType.MEDIA_NEXT -> { managerSendMediaKey("NEXTSONG"); setExitCode(0) }
      CommandType.MEDIA_VOLUMEUP -> { managerSendMediaKey("VOLUMEUP"); setExitCode(0) }
      CommandType.MEDIA_VOLUMEDOWN -> { managerSendMediaKey("VOLUMEDOWN"); setExitCode(0) }
      CommandType.MEDIA_MUTE -> { managerSendMediaKey("MUTE"); setExitCode(0) }

      CommandType.NUMPAD_0 -> { sendKeyWithInjectedMods("KP0"); setExitCode(0) }
      CommandType.NUMPAD_1 -> { sendKeyWithInjectedMods("KP1"); setExitCode(0) }
      CommandType.NUMPAD_2 -> { sendKeyWithInjectedMods("KP2"); setExitCode(0) }
      CommandType.NUMPAD_3 -> { sendKeyWithInjectedMods("KP3"); setExitCode(0) }
      CommandType.NUMPAD_4 -> { sendKeyWithInjectedMods("KP4"); setExitCode(0) }
      CommandType.NUMPAD_5 -> { sendKeyWithInjectedMods("KP5"); setExitCode(0) }
      CommandType.NUMPAD_6 -> { sendKeyWithInjectedMods("KP6"); setExitCode(0) }
      CommandType.NUMPAD_7 -> { sendKeyWithInjectedMods("KP7"); setExitCode(0) }
      CommandType.NUMPAD_8 -> { sendKeyWithInjectedMods("KP8"); setExitCode(0) }
      CommandType.NUMPAD_9 -> { sendKeyWithInjectedMods("KP9"); setExitCode(0) }
      CommandType.NUMPAD_PLUS -> { sendKeyWithInjectedMods("KPPLUS"); setExitCode(0) }
      CommandType.NUMPAD_MINUS -> { sendKeyWithInjectedMods("KPMINUS"); setExitCode(0) }
      CommandType.NUMPAD_MULTIPLY -> { sendKeyWithInjectedMods("KPASTERISK"); setExitCode(0) }
      CommandType.NUMPAD_DIVIDE -> { sendKeyWithInjectedMods("KPSLASH"); setExitCode(0) }
      CommandType.NUMPAD_ENTER -> { sendKeyWithInjectedMods("KPENTER"); setExitCode(0) }
      CommandType.NUMPAD_PERIOD -> { sendKeyWithInjectedMods("KPDOT"); setExitCode(0) }

      CommandType.UNKNOWN -> {
        val line = cmd.args.firstOrNull() ?: ""
        executeModifierCombo(line)
        setExitCode(0)
      }

      else -> setExitCode(0)
    }
    return null
  }

  private fun evaluate(expression: String): Int =
    evaluator.evaluate(expression, ::readUserVariable, ::callExpressionFunction)

  private fun callExpressionFunction(name: String): Int {
    if (name !in functions) throw DuckyExpressionSyntaxException("Function '$name' is not declared")
    val callerLine = currentLine
    val result = callFunction(name, emptyList())
    currentLine = callerLine
    return result
  }

  private fun callFunction(name: String, argsPassed: List<String>): Int {
    val def = functions[name]
      ?: throw IllegalStateException("Function '$name' is not declared")
    callDepth++
    if (callDepth > 64) {
      callDepth--
      throw IllegalStateException("Max function call depth exceeded")
    }
    try {
      val scope = mutableMapOf<String, Int>()
      for ((i, param) in def.params.withIndex()) {
        val expr = argsPassed.getOrNull(i) ?: "0"
        scope[normalizeVarName(param)] = clampU16(evaluate(expr))
      }
      localScopes.addLast(scope)
      try {
        val result = try {
          executeRange(def.body, 0, def.body.size)
          0
        } catch (r: ReturnSignal) {
          r.value
        }
        setExitCode(result)
        return result
      } finally {
        localScopes.removeLast()
      }
    } finally {
      callDepth--
    }
  }

  private data class FunctionDef(val params: List<String>, val body: List<DuckyCommand>)

  private fun normalizeVarName(name: String): String {
    val trimmed = name.trim()
    return if (trimmed.startsWith("$")) trimmed else "\$$trimmed"
  }

  private fun setVar(name: String, value: Int) {
    val key = normalizeVarName(name)
    if (internalVariables.write(key, value)) {
      if (key == DuckyScriptVariables.BUTTON_ENABLED) updateScriptButton()
      if (key == DuckyScriptVariables.INJECTING_LEDS_ENABLED || key == DuckyScriptVariables.SYSTEM_LEDS_ENABLED) {
        emitExec(mapOf(
          "type" to if (key == DuckyScriptVariables.SYSTEM_LEDS_ENABLED) "system_indicator" else "activity_indicator",
          "executionId" to executionId,
          "enabled" to (value != 0),
        ))
      }
      return
    }
    val stored = clampU16(value)
    if (localScopes.isNotEmpty()) {
      for (i in localScopes.size - 1 downTo 0) {
        val scope = localScopes.elementAt(i)
        if (scope.containsKey(key)) {
          scope[key] = stored
          return
        }
      }
    }
    globalVariables[key] = stored
  }

  private fun readUserVariable(name: String): Int? {
    for (scope in localScopes.asReversed()) {
      scope[name]?.let { return it }
    }
    return globalVariables[name]
  }

  private fun expandTextVariables(text: String): String =
    substituteTextVariables(text) { name -> readUserVariable(name) ?: internalVariables.read(name) }

  private fun parseModifierMask(tokens: List<String>): Int {
    var mask = 0
    for (raw in tokens) {
      val split = raw.split("+")
      for (t in split) {
        val upper = t.trim().uppercase(Locale.US)
        if (upper.isEmpty()) continue
        val mod = HidSpec.modifierFor(upper)
        if (mod != null) mask = mask or mod
      }
    }
    return mask
  }

  private fun sendKeyWithInjectedMods(keyName: String) {
    val key = keyName.uppercase(Locale.US)
    val keyCode = HidSpec.keyCodeFor(key) ?: return
    sendKeyWithInjectedMods(keyCode)
  }

  private fun sendKeyWithInjectedMods(keyCode: Int, modifiers: Int = 0) {
    val mask = injectedModifierMask or heldModifierMask
    manager.writeKeyboardTapWithMods(
      mask or modifiers,
      keyCode,
      heldModifiers = mask,
      extraKeys = heldKeyCodes.toList(),
    )
  }

  /**
   * ALT+numpad decimal input. The reference implementation first checks the
   * host NumLock LED; until the HID OUT reader lands, this assumes NumLock is
   * on, which it is on most desktop hosts.
   */
  private fun altChar(digits: String) {
    if (digits.isEmpty()) return
    val held = injectedModifierMask or heldModifierMask
    val alt = HidSpec.MOD_LEFT_ALT
    manager.writeKeyboardReport(alt or held, heldKeyCodes.toList())
    for (digit in digits) {
      val keyCode = HidSpec.keyCodeFor("NUMPAD$digit") ?: continue
      manager.writeKeyboardTapWithMods(
        alt or held,
        keyCode,
        heldModifiers = alt or held,
        extraKeys = heldKeyCodes.toList(),
      )
    }
    manager.writeKeyboardReport(held, heldKeyCodes.toList())
  }

  private fun altString(text: String) {
    for (ch in text) {
      val value = ch.code
      if (value < 0x20 || value > 0x7E) continue
      altChar(value.toString())
    }
  }

  /**
   * ALT+numpad codes only produce digits when NumLock is on. The host LED
   * report tells us the current state; without a reply we leave it alone
   * rather than risk toggling NumLock off.
   */
  private fun ensureNumLock() {
    val bits = manager.scriptLockBits(force = true) ?: return
    if (bits and 0x01 != 0) return
    val numLock = HidSpec.keyCodeFor("NUMLOCK") ?: 0x53
    sendKeyWithInjectedMods(numLock)
    sleepMsCancellable(50, "NumLock settle")
  }

  private fun waitForLockState(target: String) {
    val bit = when {
      target.startsWith("CAPS") -> 0x02
      target.startsWith("NUM") -> 0x01
      target.startsWith("SCROLL") -> 0x04
      else -> throw IllegalArgumentException("WAIT_FOR unsupported lock target: $target")
    }
    val wantOn = target.endsWith("ON")
    val wantOff = target.endsWith("OFF")
    val wantChange = target.endsWith("CHANGE")
    require(wantOn || wantOff || wantChange) {
      "WAIT_FOR unsupported lock target: $target"
    }
    val initial = manager.scriptLockBits(force = true)
    while (true) {
      throwIfCancelled()
      val bits = manager.scriptLockBits(force = true)
      if (bits != null) {
        val on = bits and bit != 0
        if (wantOn && on) return
        if (wantOff && !on) return
        if (wantChange && initial != null && on != (initial and bit != 0)) return
      }
      sleepMsCancellable(50, "Waiting for $target")
    }
  }

  private fun executeModifierCombo(line: String) {
    // Normalize hyphen-separated combos like "CTRL-ALT-T" to space-separated tokens
    val normalized = line.replace('-', ' ')
    if (line.isBlank()) return
    val parts = normalized.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (parts.isEmpty()) return

    var modifierMask = 0
    var targetKey: String? = null

    for (part in parts) {
      val upper = part.uppercase(Locale.US)
      val mod = HidSpec.modifierFor(upper)
      if (mod != null) modifierMask = modifierMask or mod else targetKey = upper
    }

    if (targetKey == null) {
      if (modifierMask != 0) {
        // A standalone modifier (e.g. "SHIFT" or "GUI") is a tap of the
        // modifier itself, not a no-op.
        val held = injectedModifierMask or heldModifierMask
        manager.writeKeyboardReport(modifierMask or held, heldKeyCodes.toList())
        manager.writeKeyboardReport(held, heldKeyCodes.toList())
      }
      return
    }
    val keyCode = HidSpec.keyCodeFor(targetKey) ?: return
    val finalMask = modifierMask or injectedModifierMask or heldModifierMask
    manager.writeKeyboardTapWithMods(
      finalMask,
      keyCode,
      heldModifiers = injectedModifierMask or heldModifierMask,
      extraKeys = heldKeyCodes.toList(),
    )
  }

  private fun applyHoldRelease(keySpec: String, isHold: Boolean) {
    val tokens = keySpec.split(Regex("[\\s+]+")).filter { it.isNotBlank() }
    if (tokens.isEmpty()) return
    var keyboardTouched = false
    for (token in tokens) {
      val upper = token.uppercase(Locale.US)
      val mouseButton = mouseButtonAlias(upper)
      if (mouseButton != 0) {
        val before = heldMouseButtonsMask
        heldMouseButtonsMask =
          if (isHold) heldMouseButtonsMask or mouseButton else heldMouseButtonsMask and mouseButton.inv()
        if (heldMouseButtonsMask != before) sendMouseReport(heldMouseButtonsMask, 0, 0, 0)
        continue
      }
      val mod = HidSpec.modifierFor(upper)
      if (mod != null) {
        heldModifierMask = if (isHold) heldModifierMask or mod else heldModifierMask and mod.inv()
        keyboardTouched = true
        continue
      }
      val code = HidSpec.keyCodeFor(upper) ?: continue
      keyboardTouched = true
      if (isHold) {
        if (heldKeyCodes.contains(code)) continue
        if (heldKeyCodes.size < KEYBOARD_KEY_SLOTS) {
          heldKeyCodes.add(code)
        } else {
          log.log("kbd", "HOLD ignored ($KEYBOARD_KEY_SLOTS-key rollover): $upper")
          emitExec(mapOf(
            "type" to "warning",
            "executionId" to executionId,
            "code" to "KEY_ROLLOVER",
            "lineNumber" to currentLine,
          ))
        }
      } else {
        heldKeyCodes.remove(code)
      }
    }
    if (keyboardTouched) {
      val mask = injectedModifierMask or heldModifierMask
      manager.writeKeyboardReport(mask, heldKeyCodes.toList())
    }
  }

  private fun mouseButtonAlias(name: String): Int {
    return when (name) {
      "LEFTCLICK", "LEFT_CLICK" -> 0x01
      "RIGHTCLICK", "RIGHT_CLICK" -> 0x02
      "MIDDLECLICK", "MIDDLE_CLICK", "WHEELCLICK", "WHEEL_CLICK" -> 0x04
      else -> 0
    }
  }

  private fun mouseButtonMask(button: String): Int {
    return when (button.uppercase(Locale.US)) {
      "LEFT" -> 0x01
      "RIGHT" -> 0x02
      "MIDDLE" -> 0x04
      else -> 0
    }
  }

  private fun mouseClick(button: String, count: Int) {
    val b = mouseButtonMask(button)
    if (b == 0) return
    val times = count.coerceAtLeast(1)
    repeat(times) {
      sendMouseReport(heldMouseButtonsMask or b, 0, 0, 0)
      sendMouseReport(heldMouseButtonsMask, 0, 0, 0)
    }
  }

  private fun mouseHold(button: String, dx: Int, dy: Int, count: Int) {
    val b = mouseButtonMask(button)
    if (b == 0) return
    heldMouseButtonsMask = heldMouseButtonsMask or b
    sendMouseReport(heldMouseButtonsMask, 0, 0, 0)
    val times = count.coerceAtLeast(1)
    if (dx != 0 || dy != 0) repeat(times) { sendMouseReport(heldMouseButtonsMask, dx, dy, 0) }
  }

  private fun mouseDrag(button: String, dx: Int, dy: Int, count: Int) {
    val b = mouseButtonMask(button)
    if (b == 0) return
    val prior = heldMouseButtonsMask
    heldMouseButtonsMask = heldMouseButtonsMask or b
    sendMouseReport(heldMouseButtonsMask, 0, 0, 0)
    val times = count.coerceAtLeast(1)
    repeat(times) { sendMouseReport(heldMouseButtonsMask, dx, dy, 0) }
    heldMouseButtonsMask = prior
    sendMouseReport(heldMouseButtonsMask, 0, 0, 0)
  }

  private fun mouseMove(dx: Int, dy: Int, count: Int) {
    val times = count.coerceAtLeast(1)
    repeat(times) { sendMouseReport(heldMouseButtonsMask, dx, dy, 0) }
  }

  private fun mouseScroll(direction: String, count: Int) {
    val times = count.coerceAtLeast(0)
    val wheel = if (direction.equals("DOWN", ignoreCase = true)) -1 else 1
    repeat(times) { sendMouseReport(heldMouseButtonsMask, 0, 0, wheel) }
  }

  private fun sendMouseReport(buttons: Int, dx: Int, dy: Int, wheel: Int) {
    throwIfCancelled()
    manager.sendMouseReport(buttons, dx, dy, wheel)
  }
}

internal class DuckyScriptEstimator(
  private val internalVariables: DuckyScriptVariables,
  private val estimateTextDuration: (String, Int) -> Long,
  private val estimateKeyTapDuration: () -> Long,
  delayMultiplier: Double = 1.0,
  onDelayClamp: (String) -> Unit = {},
) {
  private var defaultDelay = 0
  private var defaultStringDelay = 0
  private var pendingStringDelay: Int? = null
  private val globalVariables = mutableMapOf<String, Int>()
  private val localScopes = ArrayDeque<MutableMap<String, Int>>()
  private val functions = mutableMapOf<String, FunctionDef>()
  private var callDepth = 0
  private val evaluator = ExpressionEvaluator(internalVariables::read)
  private val timing = TimingController(delayMultiplier, onDelayClamp)
  private var elapsedMs: Long = 0
  private var remainingWork = 20_000
  private var currentLine: Int? = null

  private class ReturnSignal(val value: Int) : RuntimeException()
  private class EstimateLimit : RuntimeException("Script estimate exceeded its work limit")
  private data class FunctionDef(val params: List<String>, val body: List<DuckyCommand>)

  private fun chargeWork(count: Int = 1) {
    if (count > remainingWork) throw EstimateLimit()
    remainingWork -= count
  }

  private fun consumeStringDelay(): Int {
    val delay = pendingStringDelay ?: defaultStringDelay
    pendingStringDelay = null
    return delay
  }

  fun estimate(script: String): Long {
    if (!globalVariables.containsKey("$?")) globalVariables["$?"] = 0
    val parser = DuckyScriptParser()
    val commands = parser.parse(script)
    defaultDelay = 0
    defaultStringDelay = 0
    pendingStringDelay = null
    elapsedMs = 0
    remainingWork = 20_000

    val processed = preprocessCommands(commands)
    try {
      executeRange(processed, 0, processed.size)
    } catch (e: ReturnSignal) {
      setVar("$?", e.value)
    } catch (_: StopPayloadSignal) {
      setExitCode(0)
    } catch (e: DuckyExpressionSyntaxException) {
      e.lineNumber = currentLine
      throw e
    }

    return elapsedMs
  }

  private fun preprocessCommands(commands: List<DuckyCommand>): List<DuckyCommand> {
    val stream = mutableListOf<DuckyCommand>()
    var i = 0
    while (i < commands.size) {
      chargeWork()
      val cmd = commands[i]
      if (cmd.type == CommandType.FUNCTION) {
        val funcName = cmd.args.firstOrNull() ?: ""
        val funcArgs = if (cmd.args.size > 1) cmd.args.drop(1) else emptyList()
        val funcBody = mutableListOf<DuckyCommand>()
        i++
        while (i < commands.size && commands[i].type != CommandType.END_FUNCTION) {
          funcBody.add(commands[i])
          i++
        }
        require(i < commands.size) { "Line ${cmd.lineNumber}: missing END_FUNCTION" }
        functions[funcName] = FunctionDef(funcArgs, expandRepeatCommands(funcBody))
        i++ // skip END_FUNCTION
        continue
      }
      stream.add(cmd)
      i++
    }
    val expanded = expandRepeatCommands(stream)
    // Preserve the estimator's old REPEAT work accounting: count the copies
    // the expansion added, not the original commands.
    chargeWork((expanded.size - stream.size).coerceAtLeast(0))
    return expanded
  }

  private fun executeRange(commands: List<DuckyCommand>, start: Int, endExclusive: Int) {
    var i = start
    while (i < endExclusive) {
      chargeWork()
      val parseSpeed = internalVariables.read("\$_PAYLOAD_PARSE_SPEED") ?: 0
      if (parseSpeed > 0) elapsedMs += parseSpeed.coerceAtMost(20)
      val cmd = commands[i]
      currentLine = cmd.lineNumber
      when (cmd.type) {
        CommandType.BUTTON_DEF -> {
          internalVariables.defineButtonCallback()
          i = endButtonIndex(commands, i, endExclusive) + 1
          continue
        }
        CommandType.IF -> {
          val endIf = findMatchingEndIf(commands, i, endExclusive)
          executeIfChain(commands, i, endIf)
          i = endIf + 1
          continue
        }

        CommandType.WHILE -> {
          val endWhile = findMatchingEndWhile(commands, i, endExclusive)
          val condition = normalizeCondition(cmd.args.firstOrNull() ?: "")
          while (evaluateCondition(condition, cmd.lineNumber)) {
            chargeWork()
            executeRange(commands, i + 1, endWhile)
          }
          i = endWhile + 1
          continue
        }

        CommandType.TRY -> {
          val (catchIndex, endTry) = findMatchingEndTry(commands, i, endExclusive)
          try {
            val tryEnd = catchIndex ?: endTry
            executeRange(commands, i + 1, tryEnd)
          } catch (e: ReturnSignal) {
            throw e
          } catch (e: StopPayloadSignal) {
            throw e
          } catch (e: EstimateLimit) {
            throw e
          } catch (e: Exception) {
            if (catchIndex == null) throw e
            executeRange(commands, catchIndex + 1, endTry)
          }
          i = endTry + 1
          continue
        }

        CommandType.ELSE_IF,
        CommandType.ELSE,
        CommandType.END_IF,
        CommandType.END_WHILE,
        CommandType.END_FUNCTION,
        CommandType.CATCH,
        CommandType.END_TRY -> {
          i++
          continue
        }

        else -> {
          executeCommand(cmd)
          if (defaultDelay > 0) {
            elapsedMs += timing.scaleMs(defaultDelay).toLong()
          }
        }
      }
      i++
    }
  }

  private fun executeIfChain(commands: List<DuckyCommand>, ifIndex: Int, endIfIndex: Int) {
    data class Branch(val condition: String?, val start: Int, val end: Int)
    val branches = mutableListOf<Branch>()
    var currentCond: String? = normalizeCondition(commands[ifIndex].args.firstOrNull() ?: "")
    var currentStart = ifIndex + 1
    var depth = 0
    var scan = ifIndex + 1
    while (scan < endIfIndex) {
      val t = commands[scan].type
      when (t) {
        CommandType.IF -> depth++
        CommandType.END_IF -> if (depth > 0) depth--
        else -> {}
      }
      if (depth == 0 && (t == CommandType.ELSE_IF || t == CommandType.ELSE)) {
        branches.add(Branch(currentCond, currentStart, scan))
        currentCond = if (t == CommandType.ELSE_IF) normalizeCondition(commands[scan].args.firstOrNull() ?: "") else null
        currentStart = scan + 1
      }
      scan++
    }
    branches.add(Branch(currentCond, currentStart, endIfIndex))
    for (b in branches) {
      if (b.condition == null || evaluateCondition(b.condition, commands[b.start - 1].lineNumber)) {
        executeRange(commands, b.start, b.end)
        break
      }
    }
  }

  private fun findMatchingEndIf(commands: List<DuckyCommand>, start: Int, endExclusive: Int): Int {
    var depth = 1
    var i = start + 1
    while (i < endExclusive) {
      when (commands[i].type) {
        CommandType.IF -> depth++
        CommandType.END_IF -> {
          depth--
          if (depth == 0) return i
        }
        else -> {}
      }
      i++
    }
    return endExclusive - 1
  }

  private fun findMatchingEndWhile(commands: List<DuckyCommand>, start: Int, endExclusive: Int): Int {
    var depth = 1
    var i = start + 1
    while (i < endExclusive) {
      when (commands[i].type) {
        CommandType.WHILE -> depth++
        CommandType.END_WHILE -> {
          depth--
          if (depth == 0) return i
        }
        else -> {}
      }
      i++
    }
    return endExclusive - 1
  }

  private fun findMatchingEndTry(commands: List<DuckyCommand>, start: Int, endExclusive: Int): Pair<Int?, Int> {
    var depth = 1
    var i = start + 1
    var catchIndex: Int? = null
    while (i < endExclusive) {
      when (commands[i].type) {
        CommandType.TRY -> depth++
        CommandType.END_TRY -> {
          depth--
          if (depth == 0) return catchIndex to i
        }
        CommandType.CATCH -> if (depth == 1 && catchIndex == null) catchIndex = i
        else -> {}
      }
      i++
    }
    return catchIndex to (endExclusive - 1)
  }

  private fun normalizeCondition(raw: String): String {
    var s = raw.trim()
    if (s.isEmpty()) return "FALSE"
    s = stripOuterParensIfWhole(s)
    return s
  }

  private fun stripOuterParensIfWhole(s: String): String {
    val t = s.trim()
    if (t.length < 2) return t
    if (t.first() != '(' || t.last() != ')') return t
    var depth = 0
    for (i in t.indices) {
      when (t[i]) {
        '(' -> depth++
        ')' -> depth--
      }
      if (depth == 0 && i != t.lastIndex) return t
      if (depth < 0) return t
    }
    if (depth != 0) return t
    return t.substring(1, t.lastIndex).trim()
  }

  private fun evaluateCondition(condition: String, lineNumber: Int): Boolean {
    currentLine = lineNumber
    return evaluate(condition) != 0
  }

  private fun executeCommand(cmd: DuckyCommand) {
    when (cmd.type) {
      CommandType.STRING -> {
        val text = expandTextVariables(cmd.args.getOrNull(0) ?: "")
        elapsedMs += estimateTextDuration(text, consumeStringDelay())
        setExitCode(0)
      }

      CommandType.STRINGLN -> {
        val text = expandTextVariables(cmd.args.getOrNull(0) ?: "")
        elapsedMs += estimateTextDuration(text, consumeStringDelay())
        elapsedMs += estimateKeyTapDuration()
        setExitCode(0)
      }

      CommandType.STRING_DELAY -> {
        val delayMs = cmd.args.getOrNull(0)?.toIntOrNull() ?: 0
        val adjustedDelayMs = timing.scaleMs(delayMs)
        val text = cmd.args.getOrNull(1)?.let(::expandTextVariables)
        if (text == null) {
          pendingStringDelay = adjustedDelayMs
        } else {
          elapsedMs += estimateTextDuration(text, adjustedDelayMs)
        }
        setExitCode(0)
      }

      CommandType.DEFAULT_STRING_DELAY -> {
        defaultStringDelay = timing.scaleMs(evaluate(cmd.args.first()))
        setExitCode(0)
      }

      CommandType.DELAY -> {
        val ms = evaluate(cmd.args.first())
        elapsedMs += timing.scaleMs(ms).toLong()
        setExitCode(0)
      }

      CommandType.DETECT_OS,
      CommandType.SLEEP_UNTIL,
      CommandType.WAIT_FOR -> setExitCode(0)

      CommandType.WAIT_FOR_BUTTON_PRESS -> {
        internalVariables.write(DuckyScriptVariables.BUTTON_PUSH_RECEIVED, 1)
        setExitCode(0)
      }

      CommandType.ENABLE_BUTTON, CommandType.DISABLE_BUTTON -> {
        setVar(DuckyScriptVariables.BUTTON_ENABLED, if (cmd.type == CommandType.ENABLE_BUTTON) 1 else 0)
        setExitCode(0)
      }

      CommandType.STOP_PAYLOAD -> throw StopPayloadSignal()

      CommandType.LED_OFF -> {
        setVar(DuckyScriptVariables.SYSTEM_LEDS_ENABLED, 0)
        setVar(DuckyScriptVariables.INJECTING_LEDS_ENABLED, 0)
        setExitCode(0)
      }
      CommandType.LED_R, CommandType.LED_G -> setExitCode(0)

      CommandType.DEFAULTDELAY,
      CommandType.DEFAULT_DELAY -> {
        defaultDelay = evaluate(cmd.args.first())
        setExitCode(0)
      }

      CommandType.MODIFIER_COMBO -> {
        val line = cmd.args.firstOrNull() ?: ""
        if (hasKeyInCombo(line)) elapsedMs += estimateKeyTapDuration()
        setExitCode(0)
      }

      CommandType.INJECT_VAR -> {
        decodeDuckyKeyStroke(evaluate(cmd.args.first()))
        elapsedMs += estimateKeyTapDuration()
        setExitCode(0)
      }

      CommandType.KEYCODE,
      CommandType.RAW_KEY_DOWN,
      CommandType.RAW_KEY_UP,
      CommandType.RAW_MOD_KEY_DOWN,
      CommandType.RAW_MOD_KEY_UP,
      CommandType.MEDIA_KEY -> {
        elapsedMs += estimateKeyTapDuration()
        setExitCode(0)
      }

      CommandType.RAW_MOD_DOWN,
      CommandType.RAW_MOD_UP -> {
        setExitCode(0)
      }

      CommandType.GLOBE,
      CommandType.SYSRQ -> {
        elapsedMs += estimateKeyTapDuration()
        setExitCode(0)
      }

      CommandType.ALTCHAR -> {
        elapsedMs += estimateKeyTapDuration() * (cmd.args.firstOrNull()?.length ?: 0)
        setExitCode(0)
      }

      CommandType.ALTSTRING -> {
        val printable = (cmd.args.firstOrNull() ?: "").count { it.code in 0x20..0x7E }
        elapsedMs += estimateKeyTapDuration() * printable
        setExitCode(0)
      }

      CommandType.CALL_FUNCTION -> {
        val name = cmd.args.firstOrNull() ?: ""
        val args = if (cmd.args.size > 1) cmd.args.drop(1) else emptyList()
        callFunction(name, args)
      }

      CommandType.RETURN -> {
        val expr = cmd.args.firstOrNull() ?: "0"
        val value = if (expr.isBlank()) 0 else evaluate(expr)
        throw ReturnSignal(clampU16(value))
      }

      CommandType.VAR -> {
        val varName = cmd.args.getOrNull(0) ?: ""
        val expr = cmd.args.getOrNull(1) ?: "0"
        val value = if (expr.isBlank()) 0 else evaluate(expr)
        setVar(varName, value)
        setExitCode(0)
      }

      CommandType.RANDOM_LOWERCASE_LETTER -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        elapsedMs += estimateTextDuration("a".repeat(count), 0)
        setExitCode(0)
      }

      CommandType.RANDOM_UPPERCASE_LETTER -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        elapsedMs += estimateTextDuration("A".repeat(count), 0)
        setExitCode(0)
      }

      CommandType.RANDOM_LETTER -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        elapsedMs += estimateTextDuration("a".repeat(count), 0)
        setExitCode(0)
      }

      CommandType.RANDOM_NUMBER -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        elapsedMs += estimateTextDuration("0".repeat(count), 0)
        setExitCode(0)
      }

      CommandType.RANDOM_SPECIAL -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        elapsedMs += estimateTextDuration("!".repeat(count), 0)
        setExitCode(0)
      }

      CommandType.RANDOM_CHAR -> {
        val count = cmd.args.firstOrNull()?.toIntOrNull() ?: 1
        elapsedMs += estimateTextDuration("a".repeat(count), 0)
        setExitCode(0)
      }

      CommandType.MOUSE_CLICK,
      CommandType.MOUSE_HOLD,
      CommandType.MOUSE_DRAG,
      CommandType.MOUSE_MOVE,
      CommandType.MOUSE_SCROLL,
      CommandType.HOLD,
      CommandType.RELEASE,
      CommandType.KEYDOWN,
      CommandType.KEYUP,
      CommandType.INJECT_MOD,
      CommandType.ATTACKMODE -> {
        setExitCode(0)
      }

      CommandType.MENU,
      CommandType.ENTER,
      CommandType.ESCAPE,
      CommandType.BACKSPACE,
      CommandType.TAB,
      CommandType.SPACE,
      CommandType.CAPSLOCK,
      CommandType.NUMLOCK,
      CommandType.SCROLLLOCK,
      CommandType.PRINTSCREEN,
      CommandType.PAUSE,
      CommandType.INSERT,
      CommandType.HOME,
      CommandType.PAGEUP,
      CommandType.PAGEDOWN,
      CommandType.DELETE,
      CommandType.END,
      CommandType.UP,
      CommandType.DOWN,
      CommandType.LEFT,
      CommandType.RIGHT,
      CommandType.F1,
      CommandType.F2,
      CommandType.F3,
      CommandType.F4,
      CommandType.F5,
      CommandType.F6,
      CommandType.F7,
      CommandType.F8,
      CommandType.F9,
      CommandType.F10,
      CommandType.F11,
      CommandType.F12,
      CommandType.F13,
      CommandType.F14,
      CommandType.F15,
      CommandType.F16,
      CommandType.F17,
      CommandType.F18,
      CommandType.F19,
      CommandType.F20,
      CommandType.F21,
      CommandType.F22,
      CommandType.F23,
      CommandType.F24,
      CommandType.MEDIA_PLAYPAUSE,
      CommandType.MEDIA_STOP,
      CommandType.MEDIA_PREV,
      CommandType.MEDIA_NEXT,
      CommandType.MEDIA_VOLUMEUP,
      CommandType.MEDIA_VOLUMEDOWN,
      CommandType.MEDIA_MUTE,
      CommandType.NUMPAD_0,
      CommandType.NUMPAD_1,
      CommandType.NUMPAD_2,
      CommandType.NUMPAD_3,
      CommandType.NUMPAD_4,
      CommandType.NUMPAD_5,
      CommandType.NUMPAD_6,
      CommandType.NUMPAD_7,
      CommandType.NUMPAD_8,
      CommandType.NUMPAD_9,
      CommandType.NUMPAD_PLUS,
      CommandType.NUMPAD_MINUS,
      CommandType.NUMPAD_MULTIPLY,
      CommandType.NUMPAD_DIVIDE,
      CommandType.NUMPAD_ENTER,
      CommandType.NUMPAD_PERIOD,
      CommandType.UNKNOWN -> {
        elapsedMs += estimateKeyTapDuration()
        setExitCode(0)
      }

      else -> setExitCode(0)
    }
  }

  private fun evaluate(expression: String): Int =
    evaluator.evaluate(expression, ::readUserVariable, ::callExpressionFunction)

  private fun callExpressionFunction(name: String): Int {
    if (name !in functions) throw DuckyExpressionSyntaxException("Function '$name' is not declared")
    val callerLine = currentLine
    val result = callFunction(name, emptyList())
    currentLine = callerLine
    return result
  }

  private fun callFunction(name: String, argsPassed: List<String>): Int {
    val def = functions[name]
      ?: throw IllegalStateException("Function '$name' is not declared")
    callDepth++
    if (callDepth > 64) {
      callDepth--
      throw EstimateLimit()
    }
    try {
      val scope = mutableMapOf<String, Int>()
      for ((i, param) in def.params.withIndex()) {
        val expr = argsPassed.getOrNull(i) ?: "0"
        scope[normalizeVarName(param)] = clampU16(evaluate(expr))
      }
      localScopes.addLast(scope)
      try {
        val result = try {
          executeRange(def.body, 0, def.body.size)
          0
        } catch (r: ReturnSignal) {
          r.value
        }
        setExitCode(result)
        return result
      } finally {
        localScopes.removeLast()
      }
    } finally {
      callDepth--
    }
  }

  private fun hasKeyInCombo(line: String): Boolean {
    val normalized = line.replace('-', ' ')
    val parts = normalized.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (parts.isEmpty()) return false
    var targetKey: String? = null
    var modifierCount = 0
    for (part in parts) {
      val upper = part.uppercase(Locale.US)
      val mod = HidSpec.modifierFor(upper)
      if (mod == null) targetKey = upper else modifierCount++
    }
    // A standalone modifier is a key tap; modifiers plus a key are a combo.
    if (targetKey == null) return modifierCount > 0
    return HidSpec.keyCodeFor(targetKey) != null
  }

  private fun normalizeVarName(name: String): String {
    val trimmed = name.trim()
    return if (trimmed.startsWith("$")) trimmed else "\$$trimmed"
  }

  private fun setVar(name: String, value: Int) {
    val key = normalizeVarName(name)
    if (internalVariables.write(key, value)) return
    val stored = clampU16(value)
    if (localScopes.isNotEmpty()) {
      for (i in localScopes.size - 1 downTo 0) {
        val scope = localScopes.elementAt(i)
        if (scope.containsKey(key)) {
          scope[key] = stored
          return
        }
      }
    }
    globalVariables[key] = stored
  }

  private fun readUserVariable(name: String): Int? {
    for (scope in localScopes.asReversed()) {
      scope[name]?.let { return it }
    }
    return globalVariables[name]
  }

  private fun expandTextVariables(text: String): String =
    substituteTextVariables(text) { name -> readUserVariable(name) ?: internalVariables.read(name) }

  private fun clampU16(v: Int): Int = v.coerceIn(0, 65535)

  private fun setExitCode(v: Int) {
    setVar("$?", v)
  }
}
