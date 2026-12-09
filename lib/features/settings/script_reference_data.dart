typedef ScriptReferenceEntry = ({String syntax, String description});

const scriptReference = <String, List<ScriptReferenceEntry>>{
  'Syntax Overview': [
    (
      syntax: 'COMMAND [arguments]',
      description:
          'Write one command per line. Keywords are case-insensitive and '
          'many tolerate missing underscores, but the spellings in this '
          'reference are the safest. Indentation before commands is ignored; '
          'text inside STRING/STRINGLN blocks is literal and keeps its leading '
          'whitespace. Blocks end with their explicit END_* command.',
    ),
    (
      syntax: 'Numbers, expressions, and variables',
      description:
          'Expressions accept decimal and 0x-prefixed hexadecimal integers; '
          'inline REPEAT counts also accept 0x. Other literal counts, '
          'millisecond values, pointer deltas, and WAIT_FOR timeouts are '
          r'decimal-only. Numeric expressions can use variables ($NAME), '
          r'operators, and parentheses. Text commands such as STRING substitute '
          r'$NAME at runtime; unknown names stay literal and $? is not '
          'substituted.',
    ),
    (
      syntax: 'Comments and text blocks',
      description:
          'Use REM for a line or REM_BLOCK ... END_REM for a block. Do not use '
          '# or inline comments. STRING and STRINGLN blocks end with END_STRING '
          'or END_STRINGLN on their own line.',
    ),
    (
      syntax: 'Example\nDELAY 300\nSTRINGLN Hello from TapDucky\nGUI r\nDELAY 400\nSTRINGLN notepad\nENTER',
      description:
          'A complete payload is just a sequence of commands. This example '
          'waits, types a line, opens the Run dialog, waits, and launches '
          'Notepad.',
    ),
  ],
  'Text and Comments': [
    (
      syntax: 'STRING text / STRINGLN text',
      description:
          'Type text into the focused window. STRINGLN adds Enter. Quotes '
          r'are literal. $NAME references are substituted at runtime; an '
          r'unknown name stays literal and $? is not substituted. Match '
          'TapDucky\'s keyboard layout to the host layout.',
    ),
    (
      syntax: 'STRING ... END_STRING / STRINGLN ... END_STRINGLN',
      description:
          'Put the opener and closer on their own lines for a block. STRING '
          'joins body lines without separators; STRINGLN inserts a newline '
          'between body lines and adds a final Enter for a nonempty block. Prefix '
          'a literal closing marker with a backslash to type it instead of ending '
          'the block. Inline text may also end with a trailing closer, which is '
          'stripped before the text is typed.',
    ),
    (
      syntax:
          'STRING_POWERSHELL, STRING_BASH, STRING_BATCH, STRING_JAVASCRIPT, '
          'STRING_PYTHON, STRING_RUBY, STRING_HTML (and the STRINGLN_ variants)',
      description:
          'Language-suffixed STRING and STRINGLN forms are aliases of the '
          'plain command. On their own line they open the same block; with text '
          'they type it immediately. The language suffix documents the pasted '
          'text and does not execute, parse, or highlight the code.',
    ),
    (
      syntax: 'STRING_DELAY ms text / STRINGDELAY ms text',
      description:
          'Type one line with an additional per-character pause. The '
          'delay is an integer literal in milliseconds, not an expression. '
          'With no text, STRING_DELAY sets a one-shot delay for the next '
          'STRING or STRINGLN instead of typing a line.',
    ),
    (
      syntax: 'REM comment / REM_BLOCK ... END_REM / // comment',
      description:
          'Skip a line or a block. REMBLOCK also opens a block; use '
          'END_REM alone to close it. A line starting with // followed by a space '
          'is also a comment; //text without that space is not. Use REM rather '
          'than # or inline comments.',
    ),
    (
      syntax: 'DEFINE label replacement',
      description:
          'Replace matching text on subsequent lines, including text '
          'inside STRING blocks. Labels are case-sensitive. Labels starting '
          'with # can match inside text; other labels must be separated by '
          'whitespace or line boundaries. Replacement is a single pass.',
    ),
  ],
  'Keyboard and Media': [
    (
      syntax: 'ENTER, TAB, SPACE, ESCAPE (ESC), BACKSPACE (BKSP), DELETE (DEL)',
      description:
          'Tap an editing key once. A single A-Z or 0-9 also works as a key tap.',
    ),
    (
      syntax:
          'UP (UPARROW), DOWN (DOWNARROW), LEFT (LEFTARROW), RIGHT (RIGHTARROW)',
      description: 'Tap an arrow key.',
    ),
    (
      syntax: 'HOME, END, PAGEUP, PAGEDOWN, INSERT (INS)',
      description: 'Tap a navigation or editing key.',
    ),
    (
      syntax: 'CAPSLOCK, NUMLOCK, SCROLLLOCK, F1 through F24',
      description:
          'Tap a lock or function key. The host decides how to handle it.',
    ),
    (
      syntax: 'MENU (APP), PAUSE (BREAK), PRINTSCREEN (PRINTSCRN, PRTSCN)',
      description:
          'Tap a system key. PRINTSCRN works as a standalone command; '
          'use PRINTSCREEN or PRTSCN in a chord or HOLD.',
    ),
    (
      syntax: 'NUMPAD_0 through NUMPAD_9 / KP0 through KP9',
      description:
          'Tap a keypad digit. The underscore is optional in NUMPAD names.',
    ),
    (
      syntax:
          'NUMPAD_PLUS (KPPLUS), NUMPAD_MINUS (KPMINUS), NUMPAD_MULTIPLY (KPASTERISK), '
          'NUMPAD_DIVIDE (KPSLASH), NUMPAD_ENTER (KPENTER), NUMPAD_PERIOD (KPDOT)',
      description: 'Tap a keypad operator, Enter, or decimal key.',
    ),
    (
      syntax: 'CTRL A / CTRL-A',
      description:
          'Tap one key with modifiers; for example, select all in a text '
          'editor. Use spaces or hyphens between chord tokens. A bare modifier '
          'is tapped once; use HOLD and RELEASE to keep it down.',
    ),
    (
      syntax: 'CTRL (CONTROL), SHIFT, ALT (OPTION), GUI (WINDOWS, COMMAND, WIN)',
      description:
          'Left-side modifiers. OPTION is an alias for ALT.',
    ),
    (
      syntax: 'RCTRL (RCONTROL), RSHIFT, RALT, RGUI (RWINDOWS, RCOMMAND)',
      description: 'Right-side modifier variants.',
    ),
    (
      syntax: 'HOLD keys / KEY_DOWN key / KEYDOWN key',
      description:
          'Keep named keys or modifiers pressed. Separate tokens with spaces '
          'or +. The keyboard report has six non-modifier key slots. '
          'LEFTCLICK, RIGHTCLICK, MIDDLECLICK, and WHEELCLICK (with or without '
          'a _CLICK suffix) hold mouse buttons instead; RELEASE the same name '
          'to let go. Numeric KEY_DOWN usage forms are described under '
          'Low-level HID.',
    ),
    (
      syntax: 'RELEASE keys / KEY_UP key / KEYUP key',
      description:
          'Release specific held keys or modifiers. This does not clear '
          'the separate INJECT_MOD modifier mask. Numeric KEY_UP usage forms '
          'are described under Low-level HID.',
    ),
    (
      syntax: 'INJECT_MOD modifiers / INJECTMOD modifiers',
      description:
          'Replace the persistent modifier mask for keyboard output. '
          'Separate modifiers with spaces or +. Clear it with no argument, '
          'CLEAR, NONE, OFF, or 0.',
    ),
    (
      syntax: 'INJECT_VAR expression / INJECTVAR expression',
      description:
          'Tap a packed keyboard scancode. The low byte is the key code '
          '(0x04 to 0xDF); the high byte is the modifier mask. An ASCII value '
          'is not a keyboard scancode.',
    ),
    (
      syntax:
          'MEDIA_PLAYPAUSE (PLAYPAUSE), MEDIA_STOP (STOPCD), MEDIA_PREV (PREVIOUSSONG), '
          'MEDIA_NEXT (NEXTSONG)',
      description: 'Send a playback control on a media-capable HID interface.',
    ),
    (
      syntax:
          'MEDIA_VOLUMEUP (VOLUMEUP), MEDIA_VOLUMEDOWN (VOLUMEDOWN), MEDIA_MUTE (MUTE)',
      description:
          'Send a volume control. Media commands may have no effect when '
          'the media interface is unavailable.',
    ),
  ],
  'Low-level HID': [
    (
      syntax: 'KEYCODE expression / INJECT expression',
      description:
          'Tap one packed 16-bit keyboard value. The low byte is the HID usage '
          '(0x04 through 0xDF) and the high byte is the modifier mask. A zero '
          'usage sends a modifier-only report. KEYCODE evaluates any expression; '
          'INJECT_VAR additionally validates the low byte as a keyboard usage.',
    ),
    (
      syntax:
          'KEY_DOWN usage / KEY_UP usage (numeric) / KEYDOWN key / KEYUP key',
      description:
          'KEYDOWN and KEYUP with a key name hold or release that key. The '
          'underscore forms with a numeric usage address the HID usage table '
          'directly. Held non-modifier keys occupy the six keyboard report slots.',
    ),
    (
      syntax: 'MOD_DOWN mask / MOD_UP mask',
      description:
          'Raw press or release of a modifier bitmask: 0x01 left Ctrl, 0x02 '
          'left Shift, 0x04 left Alt, 0x08 left GUI, 0x10 right Ctrl, 0x20 '
          'right Shift, 0x40 right Alt, 0x80 right GUI. The mask is added to '
          'or removed from the held modifier state.',
    ),
    (
      syntax: 'MOD_KEY_DOWN mask usage / MOD_KEY_UP mask usage',
      description:
          'Raw combined modifier and key press/release. The first expression '
          'is the modifier mask and the second is the HID usage; both are '
          'evaluated numerically.',
    ),
    (
      syntax: 'MEDIA key',
      description:
          'Send one consumer-control key by name. Names include POWER, REBOOT, '
          'SLEEP, LOGOFF, EXIT, HOME, BACK, FORWARD, REFRESH, SNAPSHOT, PLAY, '
          'PAUSE, STOP, PLAY_PAUSE (PLAYPAUSE), NEXT_TRACK, PREV_TRACK, EJECT, '
          'VOLUME_UP, VOLUME_DOWN, MUTE, FN, BRIGHT_UP, and BRIGHT_DOWN. '
          'Requires a consumer-control report interface.',
    ),
    (
      syntax: 'GLOBE key / SYSRQ key',
      description:
          'GLOBE holds the Fn/Globe consumer usage while tapping a keyboard '
          'key. SYSRQ sends the host system-request chord (Alt + PrintScreen + '
          'key), then clears HOLD/KEY_DOWN state and held mouse buttons; the '
          'INJECT_MOD mask remains.',
    ),
    (
      syntax: 'ALTCHAR digits / ALTSTRING text / ALTCODE text',
      description:
          'Type a character or string through the host numeric keypad. '
          'TapDucky turns NumLock on when it can read the host lock state; '
          'otherwise it leaves the current state unchanged. ALTCHAR accepts '
          'decimal digits only; ALTSTRING types printable ASCII (0x20-0x7E) as '
          'Alt codes and silently skips other characters. Host support varies.',
    ),
    (
      syntax: 'DUCKY_LANG code',
      description:
          'Switch the active keyboard layout for the rest of the current run. '
          'The next run re-applies the layout saved in Settings. Accepted codes '
          'and aliases: us (en, en-us), gb (uk, en-gb), fr (fr-fr), de (de-de), '
          'es (es-es), it (it-it), pt (pt-pt), br (pt-br), ru (ru-ru), tr '
          '(tr-tr), sv (sv-se), no (nb, nb-no), dk (da, da-dk), fi (fi-fi), si '
          '(sl), hr, ca (fr-ca), be (nl-be), and hu. An unknown code falls back '
          'to US; select a layout in Settings to make it permanent.',
    ),
  ],
  'Pointer': [
    (
      syntax: 'MOUSE CLICK button [count]',
      description:
          'Click LEFT, RIGHT, or MIDDLE. POINTER is an alias for MOUSE '
          'in every form. Pointer commands require a mouse HID interface.',
    ),
    (
      syntax: 'MOUSE MOVE dx dy [count] / MOUSE SCROLL UP|DOWN [count]',
      description:
          'Move by signed relative deltas or scroll by one wheel report '
          'per count. Movement is limited to -127 through 127 per axis per report.',
    ),
    (
      syntax:
          'MOUSE HOLD button [dx [dy [count]]] / MOUSE DRAG button [dx [dy [count]]]',
      description:
          'Press a button and optionally move. HOLD leaves it down; release '
          'the button with the matching RELEASE name (for example '
          'RELEASE LEFTCLICK) because there is no MOUSE RELEASE command. DRAG '
          'restores the prior button state, so use it for a self-contained drag. '
          'Deltas default to zero. CLICK, HOLD, DRAG, and MOVE counts are integer '
          'literals, default to one, and have a minimum of one; a SCROLL count '
          'of zero sends no wheel motion.',
    ),
    (
      syntax:
          'LEFTCLICK, RIGHTCLICK, MIDDLECLICK (WHEELCLICK), '
          'MOUSEMOVE dx dy, MOUSESCROLL delta',
      description:
          'DuckyScript 1.0/2.0 pointer aliases. LEFTCLICK, RIGHTCLICK, and '
          'MIDDLECLICK click once; MOUSEMOVE moves by signed relative deltas; '
          'MOUSESCROLL uses the sign of delta for direction and its absolute '
          'value as the wheel count.',
    ),
  ],
  'Timing and Readiness': [
    (
      syntax: 'DELAY expression / DEFAULT_DELAY expression (DEFAULTDELAY)',
      description:
          'Wait once, or set a pause after subsequent executed commands. '
          'Values are milliseconds; DEFAULT_DELAY 0 disables the default pause. '
          'Scaled script delays are capped at five minutes.',
    ),
    (
      syntax:
          'DEFAULT_STRING_DELAY expression / DEFAULTSTRINGDELAY expression',
      description:
          'Set the per-character pause used by every following STRING and '
          'STRINGLN. Set it to 0 to restore the normal typing speed. A bare '
          'STRING_DELAY overrides it once for the next string only.',
    ),
    (
      syntax: 'SLEEP_UNTIL ms|epochMs|HH:MM[:SS] / SLEEPUNTIL',
      description:
          'Fewer than 10 digits mean a relative delay in milliseconds. '
          'At least 10 digits mean Unix epoch milliseconds, not seconds. A '
          'clock time uses the Android device\'s local time and rolls over to '
          'tomorrow if already reached. Only relative waits use the delay multiplier.',
    ),
    (
      syntax: 'WAIT_FOR target [timeoutMs] / WAITFOR target [timeoutMs]',
      description:
          'Wait for HOST_CONNECTED (HOST), UDC_CONFIGURED (UDC), '
          'KEYBOARD_READY (KBD_READY), MOUSE_READY, or SESSION_ARMED (ACTIVE). '
          'The integer timeout defaults to 15000 ms. A timeout raises a runtime error.',
    ),
    (
      syntax:
          'WAIT_FOR_STORAGE_ACTIVITY / WAIT_FOR_STORAGE_INACTIVITY '
          '(WAITFORSTORAGEACTIVITY / WAITFORSTORAGEINACTIVITY)',
      description:
          'ACTIVITY waits until the host changes the attached TapDucky disk '
          'image, up to ten minutes. INACTIVITY waits until no image change '
          'has occurred for STORAGE_ACTIVITY_TIMEOUT milliseconds. Both require '
          'ATTACKMODE STORAGE; INACTIVITY returns immediately without it and '
          'ACTIVITY raises an error.',
    ),
    (
      syntax: r'$_PAYLOAD_PARSE_SPEED',
      description:
          'Read/write per-instruction pause in milliseconds (0 to 65535). '
          'Values above 20 are capped at 20 ms. The setting survives '
          'RESTART_PAYLOAD and applies before each executed instruction.',
    ),
  ],
  'Control Flow and Functions': [
    (
      syntax:
          'IF expression [THEN] ... ELSE IF expression [THEN] ... ELSE ... END_IF',
      description:
          'Run only the first matching branch. ELSE IF and ELSE are optional; '
          'ELSEIF and ELSE_IF are accepted as one-word forms. THEN is optional. '
          'Compact IF(expression) is accepted, a trailing { is ignored, and the '
          'block may end with END_IF, ENDIF, ENDIF(), or a bare }.',
    ),
    (
      syntax:
          'IF_DEFINED_TRUE label ... ELSE_DEFINED ... END_IF_DEFINED / '
          'IF_NOT_DEFINED_TRUE label ... END_IF_DEFINED',
      description:
          'Preprocess-time guard used by extension headers. The label matches '
          'a DEFINE name after an optional #, case-insensitively. '
          'IF_DEFINED_TRUE is true when that define value is TRUE or a nonzero '
          'number; IF_NOT_DEFINED_TRUE inverts the test, so a missing label is '
          'true. Guards run before normal parsing, and ELSE_DEFINED is optional.',
    ),
    (
      syntax: 'WHILE expression [DO] ... END_WHILE / ENDWHILE',
      description:
          'Re-evaluate the condition before each iteration. Zero is false. '
          'WHILE(expression) is accepted, DO and a trailing { are optional, and '
          'the block may end with END_WHILE, ENDWHILE, or ENDWHILE().',
    ),
    (
      syntax: 'TRY ... CATCH ... END_TRY / ENDTRY',
      description:
          'Handle runtime failures, not parse errors, cancellation, '
          'failed Continue prompts, RETURN, STOP_PAYLOAD, or RESTART_PAYLOAD. '
          'Without CATCH, the runtime error propagates.',
    ),
    (
      syntax: 'REPEAT count / REPEAT count command',
      description:
          'Without trailing text, add copies of the previous parsed command. '
          'With trailing text, repeat that inline command instead. The count '
          'is a literal integer from 1 to 20000. Inline and legacy forms keep '
          'separate budgets, each capped at 20000 per script. Both forms expand '
          'inside function bodies, where the previous command is the previous '
          'command in that body.',
    ),
    (
      syntax: r'FUNCTION name($arg1, $arg2) ... END_FUNCTION / ENDFUNCTION',
      description:
          'Declare a function. Omit parentheses for a definition with '
          'no parameters, or use name(). Parameter names may omit the dollar '
          'prefix in the header; use it in the body. Reserved variables cannot '
          'be parameters. Function and variable names are case-sensitive.',
    ),
    (
      syntax:
          'name(expression, expression) / name() / CALL name(args) / '
          'CALL name / CALL_FUNCTION name(args)',
      description:
          'Call a function on its own line with comma-separated numeric '
          'arguments. CALL and CALL_FUNCTION are explicit aliases for the bare '
          'name(args) form; CALL name without parentheses calls with no '
          'arguments, and trailing tokens after that name are ignored. Missing '
          'arguments default to zero; extra arguments are ignored. Parameters are '
          'local; other writes update a matching active parameter or the '
          'script-wide variable. Call depth is capped at 64.',
    ),
    (
      syntax: 'RETURN [expression]',
      description:
          r'End the function with a result in 0 to 65535, also stored in $?. '
          'A bare RETURN or reaching the end of a function returns zero. A '
          'top-level RETURN ends the whole payload. Only calls written without '
          'arguments can appear inside expressions.',
    ),
    (
      syntax: 'STOP_PAYLOAD / STOPPAYLOAD',
      description:
          'End the entire script, including from a function or button callback.',
    ),
  ],
  'Variables and Expressions': [
    (
      syntax:
          r'VAR $name [= expression] / VAR $name expression / $name = expression',
      description:
          'Declare or assign a numeric variable. A declaration without a '
          'value starts at zero; user values and function arguments are clamped '
          'to 0 through 65535. Names use letters, digits, and underscores after '
          'the dollar sign. Unknown ordinary variables read as zero; unknown '
          'internal names starting with a dollar sign and underscore can fail.',
    ),
    (
      syntax: r'$?',
      description:
          'Writable status slot, but most commands reset it to zero. '
          'Read a function result before the next command overwrites it.',
    ),
    (
      syntax: '42, 0x2A, TRUE, FALSE, (expression)',
      description:
          'Use decimal or hexadecimal integers, booleans (1 or 0), and '
          'parentheses. Expressions are numeric, not strings or floating-point values.',
    ),
    (
      syntax: '+ - * / % ^',
      description:
          'Integer arithmetic. Division and remainder by zero raise an '
          'error. ^ is right-associative exponentiation, not XOR. Unary signs '
          'bind before ^. Basic arithmetic such as addition and multiplication '
          'saturates at signed 32-bit bounds before storage clamping.',
    ),
    (
      syntax: '<< >> & |',
      description:
          'Unsigned 16-bit shifts, bitwise AND, and bitwise OR. All '
          'return 16-bit results; shift counts outside 0 to 15 produce zero.',
    ),
    (
      syntax: '= == != < <= > >= ! && || AND OR',
      description:
          'Compare or combine conditions. In an expression, = aliases ==. '
          'Nonzero is true; comparisons and logical operations return 0 or 1. '
          'AND and OR evaluate both sides, even when the left side decides the result.',
    ),
  ],
  'Random Values': [
    (
      syntax:
          'RANDOM_LOWERCASE_LETTER, RANDOM_UPPERCASE_LETTER, RANDOM_LETTER, '
          'RANDOM_NUMBER, RANDOM_SPECIAL, RANDOM_CHAR [count]',
      description:
          'Type random lowercase letters, uppercase letters, mixed letters, '
          'digits, punctuation, or a mix respectively. Each command accepts an '
          'optional integer count (default and minimum 1). Underscores are optional.',
    ),
    (
      syntax: r'$_RANDOM_MIN, $_RANDOM_MAX',
      description:
          'Writable inclusive bounds for RANDOM_INT, each 0 to 65535. '
          'They start at 0 and 9. The minimum must not exceed the maximum when read.',
    ),
    (
      syntax: r'$_RANDOM_INT, $_RANDOM_UINT16',
      description:
          'Read-only draws. Each read of RANDOM_INT uses the configured '
          'inclusive bounds; RANDOM_UINT16 always draws from 0 through 65535.',
    ),
    (
      syntax: r'$_RANDOM_SEED',
      description:
          'Writable 0 to 65535. Assigning a value reseeds the generator used '
          r'by every $_RANDOM_* variable read and by keystroke jitter, so a '
          'payload that starts from a fixed seed is reproducible. Reading returns '
          'the current seed; without an assignment it is a random value chosen '
          'for the run. RANDOM_* typing commands and ATTACKMODE RANDOM identity '
          'values use their own unseeded generator and are not affected.',
    ),
    (
      syntax:
          r'$_RANDOM_ASCII_LOWER_LETTER, $_RANDOM_ASCII_UPPER_LETTER, '
          r'$_RANDOM_ASCII_LETTER, $_RANDOM_ASCII_NUMBER, '
          r'$_RANDOM_ASCII_SPECIAL, $_RANDOM_ASCII_CHAR',
      description:
          'Read-only random ASCII codes for lowercase, uppercase, mixed '
          'letters, digits, the ten specials, or the union of all five sets '
          '(72 characters) respectively. These are not packed keyboard codes.',
    ),
    (
      syntax:
          r'$_RANDOM_LOWER_LETTER_KEYCODE, $_RANDOM_UPPER_LETTER_KEYCODE, '
          r'$_RANDOM_LETTER_KEYCODE, $_RANDOM_NUMBER_KEYCODE, '
          r'$_RANDOM_SPECIAL_KEYCODE, $_RANDOM_CHAR_KEYCODE',
      description:
          'Read-only. Draw packed key codes from lowercase, uppercase, '
          'mixed letters, digits, punctuation, or all those sets. Only characters '
          'that map to a single keystroke in the selected layout are eligible. '
          'A read fails if its set has no eligible keys. Use with INJECT_VAR.',
    ),
  ],
  'Buttons and Indicators': [
    (
      syntax: 'WAIT_FOR_BUTTON_PRESS / WAITFORBUTTONPRESS',
      description:
          'Pause for Continue in an app-started run with an active app '
          'connection. It is not a host key or physical Rubber Ducky button.',
    ),
    (
      syntax: 'BUTTON_DEF ... END_BUTTON / BUTTONDEF ... ENDBUTTON',
      description:
          'Register a callback for the in-app script button as execution '
          'reaches the definition. The callback runs at an execution checkpoint. '
          'Do not nest button definitions or cross other block boundaries.',
    ),
    (
      syntax: 'ENABLE_BUTTON / DISABLE_BUTTON (ENABLEBUTTON / DISABLEBUTTON)',
      description:
          'Enable or disable the in-app script button for the current run.',
    ),
    (
      syntax:
          r'$_BUTTON_ENABLED, $_BUTTON_USER_DEFINED, $_BUTTON_PUSH_RECEIVED',
      description:
          'Writable flags (zero is off, nonzero is on). They control the '
          'script button, enable a previously defined callback, and record or '
          'clear the press flag respectively. Setting the press flag does not '
          'trigger the callback.',
    ),
    (
      syntax: r'$_BUTTON_TIMEOUT',
      description:
          'Writable button cooldown in milliseconds (0 to 65535, default '
          '1000). It is not a deadline for pressing Continue.',
    ),
    (
      syntax:
          'LED_OFF (LEDOFF), LED_R (LEDR, LED_RED), LED_G (LEDG, LED_GREEN)',
      description:
          'Set the in-app script indicator to off, red, or green. LED_OFF '
          'also clears both LED enable flags. No physical LED is controlled.',
    ),
    (
      syntax: r'$_INJECTING_LEDS_ENABLED, $_SYSTEM_LEDS_ENABLED',
      description:
          'Writable activity and system indicator flags. Both start '
          'enabled; zero disables and nonzero enables the corresponding app indicator.',
    ),
  ],
  'Host and USB Compatibility': [
    (
      syntax: 'DETECT_OS()',
      description:
          'USB re-enumerates the gadget once when passive detection is '
          'available, then waits up to 10 seconds for the probe. Bluetooth LE '
          'waits for the connected host fingerprint instead. It does not return '
          r'the OS as an expression. Read $_HOST_OS afterward (or $_OS while '
          r'unassigned); an assigned $_OS remains your override.',
    ),
    (
      syntax: r'$_OS, $_HOST_OS',
      description:
          r'$_OS is the script-visible host result. It is writable so payloads '
          'and extensions can assign an override; until assigned it reports the '
          r'inferred host. $_HOST_OS is read-only and always reports the '
          r'detected host, even after $_OS is assigned. Constants: UNKNOWN (0), '
          'WINDOWS (1), MACOS (2), LINUX (3), ANDROID (4), IOS (5), CHROMEOS (6). '
          'UNKNOWN can mean pending, unavailable, or disconnected. Assignments '
          'accept 0 to 65535 and read back verbatim; only the inferred host '
          'string is mapped to UNKNOWN. These read the session inference, not '
          'the manual OS label in the app.',
    ),
    (
      syntax:
          'EXTENSION <name> ... END_EXTENSION',
      description:
          'Extension bodies are parsed as normal code: DEFINEs and '
          'IF_DEFINED guards inside are honored, functions they declare can be '
          'called later, and top-level lines run in place. VERSION is accepted '
          'and ignored; DETECT_OS() stays native.',
    ),
    (
      syntax: r'$_CAPSLOCK_ON, $_NUMLOCK_ON, $_SCROLLLOCK_ON',
      description:
          'Read-only host lock state parsed from the latest keyboard LED '
          'report. SAVE_HOST_KEYBOARD_LOCK_STATE snapshots the current state '
          'and RESTORE_HOST_KEYBOARD_LOCK_STATE toggles only the locks that '
          'differ.',
    ),
    (
      syntax:
          r'$_SAVED_CAPSLOCK_ON, $_SAVED_NUMLOCK_ON, $_SAVED_SCROLLLOCK_ON, '
          r'$_RECEIVED_HOST_LOCK_LED_REPLY',
      description:
          'Read-only saved lock snapshot and the latch that reports whether '
          'a host LED reply has been received since the last save.',
    ),
    (
      syntax: r'$_HOST_CONFIGURATION_REQUEST_COUNT',
      description:
          'Writable weighted USB enumeration count since payload start: one '
          'per SET_CONFIGURATION, plus four for each Microsoft OS-descriptor '
          'request and each 255-byte configuration-descriptor read. Assigning '
          'a value from 0 to 65535 rebases the count, so payloads can reset it '
          'to zero before an OS probe.',
    ),
    (
      syntax: r'$_CURRENT_VID, $_CURRENT_PID, $_CURRENT_ATTACKMODE',
      description:
          'Read-only observed USB state. VID and PID use Hak5-style '
          'byte-swapped values. Mode codes are OFF (0), HID (1), storage (2), '
          'or HID plus storage (3). Reads fail when the needed state cannot be verified.',
    ),
    (
      syntax: 'ATTACKMODE (ATTACK_MODE) mode, VID_xxxx, PID_xxxx, MAN_name, PROD_name, SERIAL_value',
      description:
          'HID and OFF reconfigure the armed USB session at runtime. STORAGE '
          'and HID STORAGE attach TapDucky\'s private file-backed disk image '
          'to the target; phone storage is never exposed. VID_ and PID_ accept '
          r'1-4 hex digits, $variables, or RANDOM and make the host re-enumerate. '
          r'MAN_, PROD_, and SERIAL_ take literal text or RANDOM; a $name there '
          'is literal text, not a variable. Omitted fields keep the session '
          'baseline. SERIAL, RNDIS (RNDIS_*), and ECM_ETHERNET are accepted but '
          'keep HID because a phone cannot provide those functions; bare ECM is '
          'rejected. Over Bluetooth LE only OFF stops advertising and HID '
          'resumes it; STORAGE and identity operands are ignored, and '
          'SAVE_ATTACKMODE/RESTORE_ATTACKMODE track only the OFF state.',
    ),
    (
      syntax: 'SAVE_ATTACKMODE / RESTORE_ATTACKMODE',
      description:
          'Save the current USB mode and identity for the session or restore '
          'the last saved state, matching DuckyScript 3.0.',
    ),
    (
      syntax: 'EXFIL expression / EXFIL_DELAY ms',
      description:
          'Evaluate a 16-bit value and append it as two little-endian bytes '
          'to the app-private loot.bin file. EXFIL_DELAY is accepted as a '
          'compatibility no-op.',
    ),
    (
      syntax:
          'SAVE_HOST_KEYBOARD_LOCK_STATE / '
          'RESTORE_HOST_KEYBOARD_LOCK_STATE',
      description:
          'Save the host CapsLock, NumLock, and ScrollLock state, or toggle '
          'only the locks that differ from the saved snapshot. SAVE also clears '
          'the host LED-reply latch. The saved snapshot is available through '
          'the SAVED_* variables.',
    ),
    (
      syntax:
          'WAIT_FOR_CAPS_ON|OFF|CHANGE, WAIT_FOR_NUM_ON|OFF|CHANGE, '
          'WAIT_FOR_SCROLL_ON|OFF|CHANGE',
      description:
          'Wait until the selected host lock matches ON or OFF, or until it '
          'changes from the state observed when the wait starts. The wait has '
          'no fixed timeout and is cancelled with the run.',
    ),
    (
      syntax: 'HIDE_PAYLOAD / RESTORE_PAYLOAD / RESTART_PAYLOAD / RESET',
      description:
          'HIDE_PAYLOAD and RESTORE_PAYLOAD are accepted no-ops; they do '
          'nothing. RESTART_PAYLOAD restarts the script and resets script '
          'variables and HID/button state; PAYLOAD_PARSE_SPEED, RANDOM_SEED, '
          'RANDOM_MIN, RANDOM_MAX, and the active DUCKY_LANG layout persist. '
          'RESET releases all held keys, mouse buttons, and the INJECT_MOD mask '
          'without ending the run.',
    ),
    (
      syntax: 'ENABLE_SYSTEM_LEDS / DISABLE_SYSTEM_LEDS',
      description:
          'Enable or disable the app\'s system indicator (the on-screen pulse '
          'at run start and completion). TapDucky has no physical keyboard LED.',
    ),
    (
      syntax: 'ID value / BT_ID (BTID) value / BLE_ID (BLEID) value',
      description:
          'Identity markers. The armed USB profile already carries the chosen '
          'VID/PID and identity strings, so these in-script lines are accepted '
          'no-ops.',
    ),
    (
      syntax:
          'STAGE, END_STAGE, PREPROCESSOR_DISABLED, INJECT_PAYLOAD_LINE_NUMBER, '
          'DEBUGGER_BREAKPOINT, INJECT_BREAKPOINT_LINE_NUMBER, VERSION',
      description:
          'Compiler and IDE markers. They are accepted and ignored so payloads '
          'produced by DuckyScript tooling run unchanged.',
    ),
    (
      syntax: 'Command spelling and validation',
      description:
          'Command keywords are case-insensitive. The runtime strips '
          'underscores from many command keywords; use the spellings shown here '
          'for the best editor compatibility. Validation and timing estimates '
          'are advisory and cannot confirm host support or runtime readiness.',
    ),
    (
      syntax: r'$_JITTER_ENABLED, $_JITTER_MAX',
      description:
          'Writable keystroke jitter. JITTER_ENABLED defaults to FALSE. When '
          'TRUE every character typed by STRING, STRINGLN, STRING_DELAY, or a '
          'RANDOM_* command is followed by a random delay from 0 to JITTER_MAX '
          'milliseconds (default 20, writable 0 to 65535); an explicit '
          'per-character delay is kept as the minimum. Discrete key commands are '
          'not delayed.',
    ),
    (
      syntax: r'$_STORAGE_ACTIVE, $_STORAGE_ACTIVITY_TIMEOUT',
      description:
          'STORAGE_ACTIVE is a read-only flag that is 1 while the TapDucky '
          'disk image is attached. STORAGE_ACTIVITY_TIMEOUT (writable 0 to '
          '65535, default 1000 ms) is the inactivity threshold used by '
          'WAIT_FOR_STORAGE_INACTIVITY; activity is detected from host writes '
          'to the image.',
    ),
    (
      syntax:
          r'$_STORAGE_LEDS_ENABLED, $_LED_CONTINUOUS_SHOW_STORAGE_ACTIVITY, '
          r'$_LED_SHOW_STORAGE_ACTIVITY, $_EXFIL_LEDS_ENABLED, $_LED_SHOW_CAPS, '
          r'$_LED_SHOW_NUM, $_LED_SHOW_SCROLL',
      description:
          'Writable LED-behavior flags accepted for compatibility. '
          'LED_SHOW_STORAGE_ACTIVITY is an alias of '
          'LED_CONTINUOUS_SHOW_STORAGE_ACTIVITY. TapDucky has no Rubber Ducky '
          'LEDs, so the stored values have no visual effect.',
    ),
    (
      syntax: r'$_EXFIL_MODE_ENABLED',
      description:
          'Writable keystroke-reflection flag, default FALSE. While TRUE, '
          'TapDucky records host CapsLock (0) and NumLock (1) toggles into '
          'loot.bin, most-significant bit first. ScrollLock changes are ignored; '
          r'set $_EXFIL_MODE_ENABLED to FALSE to stop recording. Requires an '
          'armed keyboard HID channel (USB or Bluetooth LE); enabling can '
          'silently remain FALSE if reflection cannot start. Call '
          'SAVE_HOST_KEYBOARD_LOCK_STATE first, as the official payloads do, so '
          'the starting lock state is known.',
    ),
  ],
  'Payload Parameters and Examples': [
    (
      syntax: r'{{NAME}} / ${NAME}',
      description:
          'Payload parameter placeholders are replaced as text before '
          'the Kotlin parser runs. Whitespace around the name is trimmed, keys '
          'are case-sensitive, and unmatched placeholders remain unchanged. '
          r'Values are inserted as-is, without quoting or escaping; a value '
          r'containing $NAME is still substituted if it lands inside STRING or '
          'ALTSTRING text. These are not runtime variables or function '
          'parameters.',
    ),
    (
      syntax: 'Parameter key, label, type, default, description, required',
      description:
          'Configure these fields on the payload. The key matches the '
          'placeholder and the label is shown when configuring a run. Text, '
          'Number, and URL are metadata; replacement always inserts a string.',
    ),
    (
      syntax:
          'REM Focus a blank text editor first\nSTRINGLN Notes\nSTRINGLN {{NOTE}}',
      description:
          'Use a payload parameter named NOTE with a plain text value '
          'such as Review draft. The configured value is typed as the second line.',
    ),
    (
      syntax: 'STRINGLN First line\nSTRING Second line\nHOME\nSHIFT END',
      description:
          'In a blank text editor, type two lines and move the caret to '
          'the start of the second line before selecting it with Shift+End.',
    ),
  ],
};
