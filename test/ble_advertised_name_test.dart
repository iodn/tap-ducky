import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:tap_ducky/data/models/app_settings.dart';

void main() {
  test('BLE advertised name defaults, normalizes, and round-trips', () {
    expect(AppSettings.defaults().bleAdvertisedName, 'TapDucky');
    expect(AppSettings.fromJson({}).bleAdvertisedName, 'TapDucky');
    expect(
      AppSettings.normalizeBleAdvertisedName('  My   Ducky '),
      'My Ducky',
    );
    expect(AppSettings.normalizeBleAdvertisedName('   '), 'TapDucky');

    final normalized = AppSettings.normalizeBleAdvertisedName(
      List.filled(40, 'x').join(),
    );
    expect(normalized, isNotEmpty);
    expect(utf8.encode(normalized).length, lessThanOrEqualTo(24));

    final settings = AppSettings.defaults().copyWith(
      bleAdvertisedName: 'Ducky Pen',
    );
    expect(settings.toJson()['bleAdvertisedName'], 'Ducky Pen');
    expect(
      AppSettings.fromJson(settings.toJson()).bleAdvertisedName,
      'Ducky Pen',
    );
  });
}
