import 'package:flutter_test/flutter_test.dart';
import 'package:tap_ducky/data/services/ducky_script_validator.dart';

void main() {
  test('defined guards select one branch and hide excluded text', () {
    final result = DuckyScriptValidator().validate(
      'DEFINE #ON TRUE\n'
      'IF_DEFINED_TRUE #ON\n'
      'DELAY 20\n'
      'ELSE_DEFINED\n'
      'DELAY 100\n'
      'END_IF_DEFINED\n',
    );
    expect(result.hasErrors, isFalse);
    expect(result.totalDelayMs, 20);
  });

  test('inline REPEAT expands before estimation', () {
    final result = DuckyScriptValidator().validate('REPEAT 3 DELAY 20');
    expect(result.hasErrors, isFalse);
    expect(result.commandCount, 3);
    expect(result.totalDelayMs, 60);
  });

  test('embedded string blocks validate without unknown-command noise', () {
    final result = DuckyScriptValidator().validate(
      'STRINGLN_PYTHON\nprint("hi")\nEND_STRINGLN\n'
      'STRING_BASH\necho hi\nEND_STRING\n',
    );
    expect(result.hasErrors, isFalse);
    expect(
      result.issues.where((issue) => issue.message.contains('Unknown command')),
      isEmpty,
    );
  });

  test('new HID and host commands are recognized', () {
    final result = DuckyScriptValidator().validate(
      'KEYCODE 0x0204\n'
      'KEY_DOWN 0x04\n'
      'MOD_KEY_UP 0x02 0x04\n'
      'MEDIA VOLUME_UP\n'
      'GLOBE F5\n'
      'SYSRQ r\n'
      'ALTCHAR 65\n'
      'ALTSTRING Hi\n'
      'DUCKY_LANG de\n'
      'SAVE_HOST_KEYBOARD_LOCK_STATE\n'
      'WAIT_FOR_CAPS_ON\n'
      'RESTORE_HOST_KEYBOARD_LOCK_STATE\n',
    );
    expect(result.hasErrors, isFalse);
    expect(
      result.issues.where((issue) => issue.message.contains('Unknown command')),
      isEmpty,
    );
  });

  test('third-party extension containers are accepted', () {
    final result = DuckyScriptValidator().validate(
      'EXTENSION THIRD_PARTY\nREM anything\nEND_EXTENSION\nDELAY 20',
    );
    expect(result.hasErrors, isFalse);
    expect(
      result.issues.where((issue) => issue.message.contains('Unsupported extension')),
      isEmpty,
    );
  });

  test('validates ATTACKMODE operands like the engine', () {
    final validator = DuckyScriptValidator();
    for (final script in ['ATTACKMODE HDI', 'ATTACKMODE HID VID_12345', 'ATTACKMODE PID_']) {
      expect(validator.validate(script).hasErrors, isTrue, reason: script);
    }
    for (final script in [
      'ATTACKMODE HID',
      'ATTACKMODE OFF',
      'ATTACKMODE HID STORAGE',
      'ATTACKMODE VID_RANDOM PID_0x1234',
      r'ATTACKMODE VID_$vid MAN_Acme PROD_Keyboard SERIAL_123',
    ]) {
      expect(validator.validate(script).hasErrors, isFalse, reason: script);
    }
    final rndis = validator.validate('ATTACKMODE RNDIS');
    expect(rndis.hasErrors, isFalse);
    expect(rndis.hasWarnings, isTrue);
  });

  test('accepts parenthesized and brace control-flow closers', () {
    final result = DuckyScriptValidator().validate(
      'IF(1) {\nSTRING A\n}\nWHILE (1)\nDELAY 1\nEND_WHILE()',
    );
    expect(result.hasErrors, isFalse);
    expect(
      result.issues.where((issue) => issue.message.contains('Unknown command')),
      isEmpty,
    );
  });

  test('accepts either string closer and stray closers', () {
    final result = DuckyScriptValidator().validate(
      'STRING\nhello\nEND_STRINGLN\n'
      'STRINGLN\nworld\nEND_STRING\n'
      'STRING hello END_STRING\n'
      'END_STRING\nEND_STRINGLN\nEND_REM\n',
    );
    expect(result.hasErrors, isFalse);
    expect(
      result.issues.where((issue) => issue.message.contains('Unknown command')),
      isEmpty,
    );
  });
}
