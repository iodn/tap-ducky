import 'package:flutter_test/flutter_test.dart';
import 'package:tap_ducky/data/models/app_settings.dart';

void main() {
  test('notification triggers default to disabled with TDEU and TDEB', () {
    final settings = AppSettings.defaults();
    expect(settings.notificationTriggerEnabled, isFalse);
    expect(settings.notificationTriggerUsbCode, 'TDEU');
    expect(settings.notificationTriggerBleCode, 'TDEB');
  });

  test('notification trigger settings round-trip and normalize', () {
    final parsed = AppSettings.fromJson({
      'notificationTriggerEnabled': true,
      'notificationTriggerUsbCode': 'USB Ducky extra',
      'notificationTriggerBleCode': '   ',
    });
    expect(parsed.notificationTriggerEnabled, isTrue);
    expect(parsed.notificationTriggerUsbCode, 'USB');
    expect(parsed.notificationTriggerBleCode, 'TDEB');

    final saved = parsed.toJson();
    final reloaded = AppSettings.fromJson(saved);
    expect(reloaded.notificationTriggerEnabled, isTrue);
    expect(reloaded.notificationTriggerUsbCode, 'USB');
    expect(reloaded.notificationTriggerBleCode, 'TDEB');
  });

  test('empty trigger codes fall back to the supplied default', () {
    expect(AppSettings.normalizeNotificationTriggerCode('  ', 'TDEU'), 'TDEU');
  });
}
