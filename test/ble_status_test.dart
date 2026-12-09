import 'package:flutter_test/flutter_test.dart';
import 'package:tap_ducky/data/services/platform_gadget_service.dart';
import 'package:tap_ducky/state/controllers/hid_status_controller.dart';

void main() {
  test('GadgetStatus parses Bluetooth fields from the native status map', () {
    final status = GadgetStatus.fromMap(<String, dynamic>{
      'state': 'ACTIVE',
      'desiredArmed': true,
      'transport': 'ble',
      'supportAvailable': true,
      'deviceConnected': true,
      'keyboardWriterReady': true,
      'bleSupported': true,
      'bleEnabled': true,
      'blePermissionGranted': true,
      'bleAdvertising': false,
      'bleConnected': true,
      'bleBonded': true,
      'bleDeviceName': 'Host Mac (AA:BB)',
    });

    expect(status.transport, 'ble');
    expect(status.bleSupported, isTrue);
    expect(status.bleConnected, isTrue);
    expect(status.bleBonded, isTrue);
    expect(status.bleDeviceName, 'Host Mac (AA:BB)');
    expect(status.desiredArmed, isTrue);
  });

  test('HidStatus identifies an armed Bluetooth LE session', () {
    final ble = HidStatus.fromGadgetStatus(
      GadgetStatus.fromMap(<String, dynamic>{
        'state': 'ACTIVE',
        'desiredArmed': true,
        'transport': 'ble',
        'activeRoleType': 'ble_hid',
        'bleSupported': true,
        'bleAdvertising': true,
      }),
    );
    expect(ble.isBleActive, isTrue);
    expect(ble.sessionArmed, isTrue);
    expect(ble.bleAdvertising, isTrue);

    final usb = HidStatus.fromGadgetStatus(
      GadgetStatus.fromMap(<String, dynamic>{
        'state': 'ACTIVE',
        'desiredArmed': true,
        'activeRoleType': 'keyboard',
      }),
    );
    expect(usb.isBleActive, isFalse);
  });

  test('a Bluetooth profile maps to the native ble_hid role', () {
    final profile = GadgetProfile.bluetooth(
      id: 'ble_test',
      name: 'TapDucky Bluetooth LE',
    );
    final map = profile.toMap();
    expect(map['roleType'], 'ble_hid');
    expect(map['id'], 'ble_test');
    expect(map['vendorId'], 0);
    expect(map['productId'], 0);
  });

  test('BlePreflight parses readiness', () {
    final ready = BlePreflight.fromMap(<dynamic, dynamic>{
      'supported': true,
      'enabled': true,
      'granted': true,
      'ready': true,
      'message': 'Bluetooth LE is ready',
    });
    expect(ready.ready, isTrue);
    expect(ready.message, 'Bluetooth LE is ready');

    const unavailable = BlePreflight.unavailable('Bluetooth is turned off');
    expect(unavailable.ready, isFalse);
    expect(unavailable.message, 'Bluetooth is turned off');
  });
}
