// ignore: depend_on_referenced_packages
import 'package:flutter_test/flutter_test.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:tap_ducky/data/models/advanced_settings.dart';
import 'package:tap_ducky/data/services/platform_gadget_service.dart';
import 'package:tap_ducky/state/controllers/advanced_settings_controller.dart';
import 'package:tap_ducky/state/controllers/hid_status_controller.dart';
import 'package:tap_ducky/state/providers.dart';

class _LayoutBackend extends PlatformGadgetService {
  final appliedLayouts = <int>[];

  @override
  Future<void> setKeyboardLayout(int layoutId) async {
    appliedLayouts.add(layoutId);
    if (layoutId == 14) throw StateError('Layout rejected by Android');
  }
}

class _IdentityBackend extends PlatformGadgetService {
  GadgetProfile? activated;
  final activatedProfiles = <GadgetProfile>[];

  @override
  Stream<Map<String, dynamic>> get statusStream => const Stream.empty();

  @override
  Future<GadgetStatus> getStatus() async => const GadgetStatus(
    rootAvailable: true,
    supportAvailable: true,
    deviceConnected: false,
    isActive: false,
    state: 'IDLE',
  );

  @override
  Future<void> activateProfile(GadgetProfile profile) async {
    activated = profile;
    activatedProfiles.add(profile);
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('keyboard layout is saved only after Android applies it', () async {
    SharedPreferences.setMockInitialValues({});
    final backend = _LayoutBackend();
    final container = ProviderContainer.test(
      overrides: [platformGadgetServiceProvider.overrideWithValue(backend)],
    );
    await container.read(advancedSettingsControllerProvider.future);
    final controller = container.read(
      advancedSettingsControllerProvider.notifier,
    );
    final repository = await container.read(
      advancedSettingsRepositoryProvider.future,
    );

    await controller.setKeyboardLayout('French');
    expect(repository.load().keyboardLayoutId, 'fr');
    await expectLater(controller.setKeyboardLayout('de'), throwsStateError);
    expect(repository.load().keyboardLayoutId, 'fr');
    await controller.resetToDefaults();
    expect(repository.load().keyboardLayoutId, 'us');
    expect(backend.appliedLayouts, [10, 14, 0]);
  });

  test('USB identity is saved, applied to USB profiles, and reset', () async {
    SharedPreferences.setMockInitialValues({});
    final backend = _IdentityBackend();
    final container = ProviderContainer.test(
      overrides: [platformGadgetServiceProvider.overrideWithValue(backend)],
    );
    await container.read(advancedSettingsControllerProvider.future);
    final controller = container.read(
      advancedSettingsControllerProvider.notifier,
    );
    final repository = await container.read(
      advancedSettingsRepositoryProvider.future,
    );
    final hid = container.read(hidStatusControllerProvider.notifier);

    await hid.activateComposite();
    expect(backend.activated?.vendorId, 0x1d6b);
    expect(backend.activated?.productId, 0x0104);
    expect(backend.activated?.manufacturer, 'TapDucky');
    expect(backend.activated?.product, 'TapDucky Composite');

    await controller.applyUsbIdentity(
      vid: '0x1234',
      pid: '0xABCD',
      manufacturer: 'Sample',
      product: 'USB Adapter',
    );
    final saved = repository.load();
    expect(saved.defaultVid, '0x1234');
    expect(saved.defaultPid, '0xABCD');
    expect(saved.defaultManufacturer, 'Sample');
    expect(saved.defaultProduct, 'USB Adapter');

    await hid.activateComposite();
    expect(backend.activated?.vendorId, 0x1234);
    expect(backend.activated?.productId, 0xabcd);
    expect(backend.activated?.manufacturer, 'Sample');
    expect(backend.activated?.product, 'USB Adapter');

    await controller.resetUsbIdentity();
    final reset = repository.load();
    expect(reset.defaultVid, '0x1D6B');
    expect(reset.defaultPid, '0x0104');
    expect(reset.defaultManufacturer, isEmpty);
    expect(reset.defaultProduct, isEmpty);

    await hid.activateComposite();
    expect(backend.activated?.manufacturer, 'TapDucky');
    expect(backend.activated?.product, 'TapDucky Composite');
  });

  test('keyboard layout backend ids match native layout ids', () {
    const expected = <String, int>{
      'us': 0,
      'tr': 1,
      'sv': 2,
      'si': 3,
      'ru': 4,
      'pt': 5,
      'no': 6,
      'it': 7,
      'hr': 8,
      'gb': 9,
      'fr': 10,
      'fi': 11,
      'es': 12,
      'dk': 13,
      'de': 14,
      'ca': 15,
      'br': 16,
      'be': 17,
      'hu': 18,
    };

    for (final entry in expected.entries) {
      final settings = AdvancedSettings.defaults().copyWith(
        keyboardLayout: entry.key,
      );
      expect(settings.keyboardLayoutBackendId, entry.value, reason: entry.key);
    }
  });

  test('keyboard layout names from backend normalize to stable ids', () {
    const expected = <String, String>{
      'US': 'us',
      'UK': 'gb',
      'Turkish': 'tr',
      'Swedish': 'sv',
      'Slovenian': 'si',
      'Russian': 'ru',
      'Portuguese': 'pt',
      'Norwegian': 'no',
      'Italian': 'it',
      'Croatian': 'hr',
      'French': 'fr',
      'Finnish': 'fi',
      'Spanish': 'es',
      'Danish': 'dk',
      'German': 'de',
      'Canadian': 'ca',
      'Brazilian': 'br',
      'Belgian': 'be',
      'Hungarian': 'hu',
    };

    for (final entry in expected.entries) {
      expect(
        AdvancedSettings.normalizeKeyboardLayoutId(entry.key),
        entry.value,
        reason: entry.key,
      );
    }
  });

  test('execute selected payload binding round-trips', () {
    final settings = AdvancedSettings.defaults().copyWith(
      executeSelectedPayloadId: 'payload-7',
    );
    expect(settings.toJson()['executeSelectedPayloadId'], 'payload-7');
    expect(
      AdvancedSettings.fromJson(settings.toJson()).executeSelectedPayloadId,
      'payload-7',
    );
    expect(AdvancedSettings.fromJson({}).executeSelectedPayloadId, isEmpty);
  });

  test('execute selected payload binding is saved and cleared', () async {
    SharedPreferences.setMockInitialValues({});
    final container = ProviderContainer.test();
    await container.read(advancedSettingsControllerProvider.future);
    final controller = container.read(
      advancedSettingsControllerProvider.notifier,
    );
    final repository = await container.read(
      advancedSettingsRepositoryProvider.future,
    );

    await controller.setExecuteSelectedPayloadId('payload-7');
    expect(repository.load().executeSelectedPayloadId, 'payload-7');

    await controller.setExecuteSelectedPayloadId('');
    expect(repository.load().executeSelectedPayloadId, isEmpty);
  });

  test('USB and Bluetooth arm toggles have independent hotkeys', () async {
    SharedPreferences.setMockInitialValues({});
    final container = ProviderContainer.test();
    await container.read(advancedSettingsControllerProvider.future);
    final controller = container.read(
      advancedSettingsControllerProvider.notifier,
    );
    final repository = await container.read(
      advancedSettingsRepositoryProvider.future,
    );

    await controller.setHotkey('arm_toggle_usb', 'Volume Up (double-tap)');
    await controller.setHotkey('arm_toggle_ble', 'Volume Down (double-tap)');

    final saved = repository.load();
    expect(saved.hotkeys['arm_toggle_usb'], 'Volume Up (double-tap)');
    expect(saved.hotkeys['arm_toggle_ble'], 'Volume Down (double-tap)');
  });
}
