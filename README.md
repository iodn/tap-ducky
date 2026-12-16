<p align="center">
  <img src="assets/images/logo.png" width="140" alt="TapDucky logo">
</p>

<h1 align="center">TapDucky - Android USB and Bluetooth HID Keystroke Injector</h1>

<p align="center">
  DuckyScript 1.0 and DuckyScript 3.0 payload runner for rooted Android, with USB HID and Bluetooth LE HID output.
</p>

<p align="center">
  <a href="https://github.com/iodn/tap-ducky/releases"><img alt="GitHub release" src="https://img.shields.io/github/v/release/iodn/tap-ducky"></a>
  <a href="LICENSE"><img alt="License" src="https://img.shields.io/github/license/iodn/tap-ducky"></a>
  <a href="https://github.com/iodn/tap-ducky/issues"><img alt="Issues" src="https://img.shields.io/github/issues/iodn/tap-ducky"></a>
  <img alt="Android 11+" src="https://img.shields.io/badge/Android-11%2B-green">
  <img alt="Root required" src="https://img.shields.io/badge/Root-required-red">
</p>

<p align="center">
  <a href="https://f-droid.org/en/packages/org.kaijinlab.tap_ducky/"><img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png" height="80" alt="Get it on F-Droid"></a>
  <a href="https://github.com/iodn/tap-ducky/releases"><img src="assets/images/get-it-on-github.png" height="80" alt="Get it on GitHub"></a>
</p>

TapDucky turns a rooted Android phone into a programmable HID device. Write or import a DuckyScript payload, choose USB or Bluetooth LE, and run it from the app, a schedule, a dial code, a volume-key gesture, or a matching notification.

## Features

- **USB HID** - keyboard, mouse, or composite gadget, configurable VID/PID, manufacturer/product strings, and power draw. Host OS is inferred passively from USB enumeration.
- **Bluetooth LE HID** - HOGP keyboard, mouse, and consumer control, configurable advertised name, battery service, host OS inferred from the GATT client fingerprint.
- **DuckyScript engine** - supports DuckyScript 1.0 and 3.0: text, keys, modifiers, pointer, timing, REPEAT, variables, expressions, IF/WHILE, functions, TRY/CATCH, host/lifecycle commands, and random generators.
- **Payload library** - editor with validation, parameters, tags, share/export, GitHub payload sources, and optional Digispark `.ino` conversion.
- **Execution** - parameter prompts, run/cancel, live console, execution history, and level-filtered logs.
- **Automation** - one-time, cold-start, foreground, and armed-session schedules, dial shortcuts, volume-key hotkeys, notification triggers.
- **Diagnostics** - root/UDC/gadget status, HID writer readiness, host connection state, host OS, and storage loot overview.

## Requirements

- Rooted Android 11+ device with Linux USB gadget (ConfigFS) support.
- A physical device. Emulators cannot validate USB gadget or HID behavior.
- Bluetooth LE advertising support for the BLE transport.
- Notification access for notification triggers.

## Installation

1. Install from [F-Droid](https://f-droid.org/en/packages/org.kaijinlab.tap_ducky/) or the [latest GitHub release](https://github.com/iodn/tap-ducky/releases).
2. Grant root when your root manager asks.
3. Open TapDucky, choose USB or Bluetooth in **Arm Session**, and run a test payload from **Execute**.

## DuckyScript support

The keystroke engine is implemented on-device in Kotlin and runs the same script over USB or Bluetooth LE. It supports **DuckyScript 1.0** and **DuckyScript 3.0**. The engine does not require a version declaration: any command it implements runs in any payload. The 1.0 and 3.0 columns show what runs in a script written to each language style, TapDucky extensions are noted in the table.

| Capability | 1.0 | 3.0 | Notes |
|---|:---:|:---:|---|
| `STRING`, `STRINGLN`, and multiline blocks | ✅ | ✅ | Blocks end with `END_STRING` / `END_STRINGLN`. |
| `DELAY`, `DEFAULTDELAY` | ✅ | ✅ | Base delay scales with the run-time delay multiplier. |
| `STRING_DELAY` | ✅ | ✅ | Per-character delay, accepted in either script style. |
| `REM`, `REM_BLOCK`, `//` comments | ✅ | ✅ | |
| Named keys, modifiers, and combos | ✅ | ✅ | Full key and alias table below. |
| `REPEAT N` and `REPEAT N command` | ✅ | ✅ | Inline and legacy forms, each budget is capped at 20,000 repetitions. |
| Pointer commands (`MOUSE` / `POINTER`) | ✅ | ✅ | Click, hold, drag, move, scroll. |
| `HOLD`, `RELEASE` | - | ✅ | Held non-modifier keys use the six keyboard report slots. |
| Explicit HID: `KEYCODE`/`INJECT`, `KEY_DOWN`/`KEY_UP`, `MOD_DOWN`/`MOD_UP`, `MOD_KEY_DOWN`/`MOD_KEY_UP` | - | ✅ | Numeric HID usage codes and modifier masks. |
| `INJECT_MOD`, `INJECT_VAR` | - | ✅ | Persistent modifier mask and expression-driven injection. |
| `IF` / `ELSE IF` / `ELSE` / `END_IF`, `WHILE` | - | ✅ | Nested control flow, non-zero is true. |
| `FUNCTION`, `CALL`/`CALL_FUNCTION`, `RETURN` | - | ✅ | Arguments, local scope, `$?` result, call depth 64. |
| `TRY` / `CATCH` / `END_TRY` | - | ✅ | Handles runtime failures, does not catch cancellation or parse errors. |
| `DEFINE` text substitution | ✅ | ✅ | Expanded before parsing. |
| `VAR`, expressions, `$?` | - | ✅ | Integers 0-65535, arithmetic, bitwise, comparison, logical operators. |
| System variables and `DETECT_OS()` | - | ✅ | `$_OS`, `$_HOST_OS`, random, lock, storage, LED, and exfil variables. |
| Random generators | - | ✅ | `RANDOM_LOWERCASE_LETTER`, `RANDOM_UPPERCASE_LETTER`, `RANDOM_LETTER`, `RANDOM_NUMBER`, `RANDOM_SPECIAL`, `RANDOM_CHAR`. |
| Host/lifecycle: `WAIT_FOR_*`, `SLEEP_UNTIL`, `SAVE/RESTORE_ATTACKMODE`, `HIDE/RESTORE/RESTART_PAYLOAD`, `RESET`, `STOP_PAYLOAD` | - | ✅ | USB-specific waits require the USB transport. |
| `BUTTON_DEF`, `WAIT_FOR_BUTTON_PRESS`, `ENABLE_BUTTON`, system LEDs | - | ✅ | Phone-side buttons and indicators. |
| `GLOBE`, `SYSRQ`, `ALTCHAR`/`ALTSTRING`/`ALTCODE`, `DUCKY_LANG` | - | ✅ | Host support varies, `ALTCHAR` is host-dependent. |
| `ATTACKMODE`, `ID`, `BT_ID`/`BLE_ID` | - | ◐ | HID, OFF, and private-image STORAGE work. `SERIAL`, `RNDIS`, and `ECM` tokens are accepted but stay HID. |
| `EXFIL`, `EXFIL_DELAY` | - | ◐ | Writes to TapDucky's app-private loot file, no network exfiltration. |
| `IF_DEFINED_TRUE` guard blocks | - | ✅ | Preprocess-time extension guards. |
| Parameters `{{NAME}}` / `${NAME}` | - | - | TapDucky extension, resolved before execution. |

Legend: ✅ supported, ◐ supported with platform limits, - not part of that language version.

**Transport note:** USB-only features are storage, attack modes, USB identity, and the USB readiness waits. Over Bluetooth LE, keyboard, mouse, consumer control, and host OS detection are available, USB storage commands have no effect.

The exhaustive command, variable, and example reference is built into the app: **Settings > Library > DuckyScript reference**.

### Keys, aliases, and explicit HID codes

There are two ways to address a key:

1. **By name**, with optional aliases. Key names are case-insensitive and ignore underscores during lookup, so `PAGEUP`, `PAGE_UP`, `DOWNARROW`, `DOWN_ARROW`, `NUM_LOCK`, and `CAPS_LOCK` all work. Modifier names do not ignore underscores: use `CTRL`, `RCTRL`, and so on.
2. **By explicit HID usage code** with `KEYCODE`, `INJECT`, `KEY_DOWN`/`KEY_UP`, `MOD_DOWN`/`MOD_UP`, or `MOD_KEY_DOWN`/`MOD_KEY_UP`.

An alias is not a separate feature: it is another spelling of the same named key. Explicit HID codes are the numeric path for usages that do not have a name in the table.

| Named key | Accepted aliases |
|---|---|
| `ENTER` | - |
| `ESCAPE` | `ESC` |
| `BACKSPACE` | `BKSP` |
| `DELETE` | `DEL` |
| `INSERT` | `INS` |
| `TAB`, `SPACE`, `HOME`, `END` | - |
| `UP` | `UPARROW`, `UP_ARROW` |
| `DOWN` | `DOWNARROW`, `DOWN_ARROW` |
| `LEFT` | `LEFTARROW`, `LEFT_ARROW` |
| `RIGHT` | `RIGHTARROW`, `RIGHT_ARROW` |
| `PAGEUP` | `PAGE_UP` |
| `PAGEDOWN` | `PAGE_DOWN` |
| `PRINTSCREEN` | `PRINTSCRN`, `PRTSCN`, `PRINT_SCREEN` |
| `PAUSE` | `BREAK` |
| `CAPSLOCK` | `CAPS_LOCK` |
| `NUMLOCK` | `NUM_LOCK` |
| `SCROLLLOCK` | `SCROLL_LOCK` |
| `MENU` | `APP` |
| `F1`-`F24` | - |
| `NUMPAD0`-`NUMPAD9` | `NUMPAD_0`-`NUMPAD_9`, `KP0`-`KP9` |
| `NUMPAD_DIVIDE`, `NUMPAD_MULTIPLY`, `NUMPAD_MINUS`, `NUMPAD_PLUS`, `NUMPAD_ENTER`, `NUMPAD_PERIOD` | `KPSLASH`, `KPASTERISK`, `KPMINUS`, `KPPLUS`, `KPENTER`, `KPDOT` |
| `A`-`Z`, `0`-`9` | Single characters map to their HID usages. |

| Modifier | Aliases | Right-hand variant |
|---|---|---|
| `CTRL` | `CONTROL` | `RCTRL`, `RCONTROL` |
| `SHIFT` | - | `RSHIFT` |
| `ALT` | `OPTION` | `RALT` |
| `GUI` | `WINDOWS`, `COMMAND`, `WIN` | `RGUI`, `RWINDOWS`, `RCOMMAND` |

Combos can use spaces or a hyphen: `GUI r`, `CTRL ALT DEL`, `CTRL-A`. Held keys use `HOLD`/`RELEASE` or the numeric forms. Explicit HID examples:

```text
KEYCODE 0x04
KEYCODE 0x0204
KEY_DOWN 0x04
KEY_UP 0x04
MOD_DOWN 0x02
MOD_UP 0x02
MOD_KEY_DOWN 0x02 0x04
MOD_KEY_UP 0x02 0x04
```

`KEYCODE 0x04` taps A. `KEYCODE 0x0204` packs left Shift in the high byte and A in the low byte, producing Shift+A. The remaining pairs hold and release a key, a modifier, and a modifier+key combination.

Modifier mask bits: `0x01` left Ctrl, `0x02` left Shift, `0x04` left Alt, `0x08` left GUI, `0x10` right Ctrl, `0x20` right Shift, `0x40` right Alt, `0x80` right GUI.

`MEDIA` accepts the DuckyScript 3.0 consumer names, including `POWER`, `REBOOT`, `SLEEP`, `LOGOFF`, `EXIT`, `HOME`, `BACK`, `FORWARD`, `REFRESH`, `SNAPSHOT`, `PLAY`, `PAUSE`, `STOP`, `PLAY_PAUSE` (`PLAYPAUSE`), `NEXT_TRACK`, `PREV_TRACK`, `EJECT`, `VOLUME_UP`, `VOLUME_DOWN`, `MUTE`, `FN`, `BRIGHT_UP`, and `BRIGHT_DOWN`. TapDucky also accepts `MEDIA_PLAYPAUSE`, `MEDIA_STOP`, `MEDIA_PREV`, `MEDIA_NEXT`, `MEDIA_VOLUMEUP`, `MEDIA_VOLUMEDOWN`, `MEDIA_MUTE`, and the short forms `VOLUMEUP` and `VOLUMEDOWN`.

Pointer syntax:

```text
MOUSE CLICK LEFT 2
MOUSE MOVE 40 -20 3
MOUSE SCROLL DOWN 5
MOUSE HOLD LEFT 20 10 3
MOUSE DRAG LEFT 30 0 1
```

### Examples

DuckyScript 1.0:

```text
REM Open Notepad and type a line
DELAY 500
GUI r
DELAY 400
STRINGLN notepad
ENTER
DELAY 600
STRINGLN Hello from TapDucky
```

DuckyScript 3.0:

```text
REM Type three numbered lines
VAR $count = 3
WHILE $count > 0
    STRINGLN Message $count
    DELAY 250
    $count = $count - 1
END_WHILE
```

## Automation

- **Scheduler** - run once at a date/time, on cold start, on foreground, or when a session is armed. Optional daily time window.
- **Dial shortcuts** - `*#*#38250#*#*`, `*#*#38251#*#*`, `*#*#38252#*#*`, and `*#*#38253#*#*`. Each can run the last script or a bound payload, in the background with auto-arm.
- **Hotkeys** - volume Up/Down double-tap, triple-tap, or long-press. Actions include arm/disarm the last session, arm/disarm USB, arm/disarm Bluetooth, stop execution, execute the most recent payload, and execute a bound payload.
- **Notification triggers** - with notification access enabled, a notification containing `TDEU <payload name>` arms USB and runs that payload, `TDEB <payload name>` arms Bluetooth and does the same. Both codes are editable in **Settings > Advanced > Notification triggers**.

Trigger settings live in **Settings > Advanced**. Command presets, dial shortcuts, hotkeys, and notification triggers are ordered the same way in the app.

## Usage

- **Create or import a payload**: Payloads > new payload or GitHub Store. Add parameters if needed.
- **Run it**: Execute > select payload > fill parameters > Run. Live output appears in the console and Logs.
- **Schedule it**: Schedule > choose a trigger and payload.
- **Configure HID**: Settings > Keyboard & USB for keyboard layout, USB controller, and USB identity, Settings > Bluetooth for the advertised name.

## Device diagnostics

The Device and session screens show root status, UDC list, gadget state, HID writer readiness, host connection, and the inferred host OS. USB detection uses passive enumeration evidence, Bluetooth LE uses the GATT client fingerprint. Ambiguous or unsupported cases fall back to the saved manual label or Unknown. Scripts read the active result through `$_OS` or the read-only `$_HOST_OS`.

## Build from source

```sh
flutter pub get
flutter build apk --release
```

Use `flutter build apk --debug` for a debug build. A rooted physical device is still required to exercise the USB gadget or BLE HID stack.

## Screenshots

<p>
  <img width="180" height="400" alt="TapDucky app screenshot 1" src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" />
  <img width="180" height="400" alt="TapDucky app screenshot 2" src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" />
  <img width="180" height="400" alt="TapDucky app screenshot 3" src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" />
  <img width="180" height="400" alt="TapDucky app screenshot 4" src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" />
  <img width="180" height="400" alt="TapDucky app screenshot 5" src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" />
  <img width="180" height="400" alt="TapDucky app screenshot 6" src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" />
  <img width="180" height="400" alt="TapDucky app screenshot 7" src="fastlane/metadata/android/en-US/images/phoneScreenshots/7.png" />
  <img width="180" height="400" alt="TapDucky app screenshot 8" src="fastlane/metadata/android/en-US/images/phoneScreenshots/8.png" />
  <br><br><br>
  <img src="fastlane/metadata/android/en-US/images/featureGraphic.png" alt="TapDucky Banner App" style="display:block; height:260px; width:auto;">
</p>

## Contributing

Fork the repository, create a branch, and open a pull request with the change and a short description. Bug reports and feature requests belong in [Issues](https://github.com/iodn/tap-ducky/issues).

## License

GNU GPLv3. See [LICENSE](LICENSE).

## Related KaijinLab apps

| App | Description |
|---|---|
| [IR Blaster](https://github.com/iodn/android-ir-blaster) | Test infrared hardware on compatible devices. |
| [USBDevInfo](https://github.com/iodn/android-usb-device-info) | Inspect connected USB devices. |
| [GadgetFS](https://github.com/iodn/gadgetfs) | Explore Android USB gadget functionality. |
| [Hush](https://github.com/iodn/android-privacy-hush) | Android privacy control. |
| [HIDWiggle](https://github.com/iodn/hid-wiggle) | USB gadget mouse jiggler. |
| [AKTune](https://github.com/iodn/android-kernel-tweaker) | Android kernel auto-tuner. |
