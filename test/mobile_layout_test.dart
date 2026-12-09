import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tap_ducky/app/theme.dart';
import 'package:tap_ducky/data/db/usb_ids_db.dart';
import 'package:tap_ducky/data/models/advanced_settings.dart';
import 'package:tap_ducky/data/models/app_settings.dart';
import 'package:tap_ducky/data/models/host_os.dart';
import 'package:tap_ducky/data/models/log_entry.dart';
import 'package:tap_ducky/data/models/payload.dart';
import 'package:tap_ducky/data/models/scheduled_task.dart';
import 'package:tap_ducky/data/services/storage_loot_service.dart';
import 'package:tap_ducky/features/dashboard/dashboard_screen.dart';
import 'package:tap_ducky/features/execute/execute_screen.dart';
import 'package:tap_ducky/features/payloads/payload_editor_screen.dart';
import 'package:tap_ducky/features/schedule/schedule_editor_screen.dart';
import 'package:tap_ducky/features/schedule/schedule_screen.dart';
import 'package:tap_ducky/features/payloads/payloads_screen.dart';
import 'package:tap_ducky/features/settings/advanced_settings_screen.dart';
import 'package:tap_ducky/features/settings/settings_screen.dart';
import 'package:tap_ducky/state/controllers/advanced_settings_controller.dart';
import 'package:tap_ducky/state/controllers/app_settings_controller.dart';
import 'package:tap_ducky/state/controllers/execution_controller.dart';
import 'package:tap_ducky/state/controllers/hid_status_controller.dart';
import 'package:tap_ducky/state/controllers/logs_controller.dart';
import 'package:tap_ducky/state/controllers/payloads_controller.dart';
import 'package:tap_ducky/state/controllers/run_observation_controller.dart';
import 'package:tap_ducky/state/controllers/scheduler_controller.dart';
import 'package:tap_ducky/state/providers.dart';
import 'package:tap_ducky/widgets/ducky_script_text.dart';
import 'package:tap_ducky/widgets/task_bar.dart';
import 'package:tap_ducky/widgets/arm_profile_sheet.dart';

class _HidStatus extends HidStatusController {
  String? armedProfile;

  void connectHost({bool ready = true, bool detectionAvailable = true}) {
    state = state.copyWith(
      sessionArmed: true,
      gadgetBound: true,
      deviceConnected: ready,
      pcConnected: true,
      inferredHostOs: detectionAvailable ? HostOs.windows : HostOs.unknown,
      hostOsDetectionAvailable: detectionAvailable,
    );
  }

  @override
  HidStatus build() => const HidStatus(
    rootAvailable: true,
    hidSupported: true,
    sessionArmed: false,
    deviceConnected: false,
  );

  void connectBle({bool detecting = false}) {
    state = state.copyWith(
      sessionArmed: true,
      transport: 'ble',
      activeProfileType: 'ble_hid',
      deviceConnected: true,
      pcConnected: true,
      bleConnected: true,
      keyboardWriterReady: true,
      bleDeviceName: 'Test PC (AA:BB:CC:DD:EE:FF)',
      inferredHostOs: detecting ? HostOs.unknown : HostOs.windows,
      hostOsDetectionAvailable: true,
      hostOsDetecting: detecting,
    );
  }

  @override
  Future<void> activateComposite() async {
    armedProfile = 'composite';
    state = state.copyWith(sessionArmed: true);
  }

  @override
  Future<void> activateBle() async {
    armedProfile = 'ble';
    state = state.copyWith(sessionArmed: true);
  }
}

class _Settings extends AppSettingsController {
  _Settings({this.lastProfileType = 'composite'});

  final String lastProfileType;
  String? get savedProfile => state.value?.lastProfileType;

  void updateTiming({double? pauses, double? keys}) {
    state = AsyncData(state.requireValue.copyWith(delayMultiplier: pauses, typingSpeedFactor: keys));
  }

  @override
  Future<AppSettings> build() async =>
      AppSettings.defaults().copyWith(lastProfileType: lastProfileType);

  @override
  Future<void> setLastProfileType(String profileType) async {
    state = AsyncData(
      state.requireValue.copyWith(lastProfileType: profileType),
    );
  }

  @override
  Future<void> setBleAdvertisedName(String raw) async {
    state = AsyncData(
      state.requireValue.copyWith(
        bleAdvertisedName: AppSettings.normalizeBleAdvertisedName(raw),
      ),
    );
  }
}

class _Layouts extends AdvancedSettingsController {
  @override
  Future<AdvancedSettings> build() async => AdvancedSettings.defaults();

  void select(String id) {
    state = AsyncData(state.requireValue.copyWith(keyboardLayout: id));
  }

  @override
  Future<void> applyUsbIdentity({
    required String vid,
    required String pid,
    required String manufacturer,
    required String product,
  }) async {
    state = AsyncData(
      state.requireValue.copyWith(
        defaultVid: vid,
        defaultPid: pid,
        defaultManufacturer: manufacturer,
        defaultProduct: product,
      ),
    );
  }

  @override
  Future<void> resetUsbIdentity() async {
    final defaults = AdvancedSettings.defaults();
    state = AsyncData(
      state.requireValue.copyWith(
        defaultVid: defaults.defaultVid,
        defaultPid: defaults.defaultPid,
        defaultManufacturer: '',
        defaultProduct: '',
      ),
    );
  }
}

class _UsbReferenceDb implements UsbIdsDb {
  @override
  Future<List<UsbProduct>> searchProducts(String query) async => query == 'sample adapter'
      ? const [UsbProduct(vid: 0x1234, pid: 0xabcd, vendorName: 'Sample', productName: 'USB Adapter')]
      : const [];

  @override
  Future<void> close() async {}
}

class _RejectingKeyboardSettings extends _Settings {
  @override
  Future<void> setTypingSpeedFactor(double v) async {
    throw StateError('Android rejected the requested timing');
  }
}

class _Payloads extends PayloadsController {
  _Payloads(this.items);
  final List<Payload> items;

  @override
  Future<List<Payload>> build() async => items;
}

class _Schedules extends SchedulerController {
  _Schedules(this.items);

  final List<ScheduledTask> items;

  @override
  Future<List<ScheduledTask>> build() async => items;
}

class _Logs extends LogsController {
  @override
  Future<List<LogEntry>> build() async => [];
}

class _RunningExecution extends ExecutionController {
  @override
  ExecutionState build() => ExecutionState.idle();

  @override
  Future<void> runPayload(Payload payload, Map<String, String> params, {bool recordTimeline = false}) async {
    ref.read(runObservationProvider.notifier)
      ..start('test')
      ..observe('test', {'type': 'start', 'progressDeterminate': true});
    state = ExecutionState(
      isRunning: true,
      progress: 0.25,
      status: 'Executing',
      executionId: 'test',
      payloadName: payload.name,
    );
  }
}

class _WaitingExecution extends ExecutionController {
  String? confirmedPrompt;

  @override
  ExecutionState build() => const ExecutionState(
    isRunning: true,
    progress: 0.25,
    status: 'Waiting for you to press Continue',
    executionId: 'test',
    buttonPromptId: 'prompt',
  );

  @override
  Future<void> confirmButtonPrompt(String promptId) async {
    confirmedPrompt = promptId;
    state = state.copyWith(clearButtonPrompt: true);
  }
}

class _FakeStorageLootService extends StorageLootService {
  _FakeStorageLootService({required this.storage, this.fail = false});

  final StorageOverview storage;
  final bool fail;
  final List<int> requestedSizes = <int>[];

  @override
  Future<StorageOverview> getStorageOverview({int limit = 2000}) async {
    if (fail) throw PlatformException(code: 'ERR', message: 'unavailable');
    return storage;
  }

  @override
  Future<LootOverview> getLootOverview({int previewLimit = 4096}) async =>
      LootOverview.empty();

  @override
  Future<bool> setStorageImageSize(int sizeBytes) async {
    requestedSizes.add(sizeBytes);
    return true;
  }
}

Future<void> _pumpScreen(
  WidgetTester tester,
  Widget screen, {
  required Size size,
  List<Payload> payloads = const [],
  List<ScheduledTask> tasks = const [],
  _HidStatus? hid,
  _Settings? settings,
  ExecutionController? execution,
  UsbIdsDb? usbDb,
  _Layouts? layouts,
  StorageLootService? storageLoot,
}) async {
  tester.view.devicePixelRatio = 1;
  tester.view.physicalSize = size;
  addTearDown(tester.view.resetDevicePixelRatio);
  addTearDown(tester.view.resetPhysicalSize);

  await tester.pumpWidget(
    ProviderScope(
      overrides: [
        hidStatusControllerProvider.overrideWith(() => hid ?? _HidStatus()),
        appSettingsControllerProvider.overrideWith(
          () => settings ?? _Settings(),
        ),
        advancedSettingsControllerProvider.overrideWith(() => layouts ?? _Layouts()),
        payloadsControllerProvider.overrideWith(() => _Payloads(payloads)),
        schedulerControllerProvider.overrideWith(() => _Schedules(tasks)),
        logsControllerProvider.overrideWith(_Logs.new),
        if (usbDb != null) usbIdsDbProvider.overrideWith((ref) async => usbDb),
        if (execution != null)
          executionControllerProvider.overrideWith(() => execution),
        if (storageLoot != null)
          storageLootServiceProvider.overrideWithValue(storageLoot),
      ],
      child: MaterialApp(
        theme: AppTheme.light(),
        builder: (context, child) => MediaQuery(
          data: MediaQuery.of(
            context,
          ).copyWith(textScaler: TextScaler.linear(2)),
          child: child!,
        ),
        home: screen,
      ),
    ),
  );
  await tester.pumpAndSettle();
}

final _longName = List.filled(24, 'LongPayloadName').join();
final _longParameter = PayloadParameter(
  key: 'shared',
  label: List.filled(24, 'LongParameterLabel').join(),
  type: 'string',
  defaultValue: 'First default',
  description: List.filled(24, 'LongParameterDescription').join(),
  required: false,
);
final _longPayload = Payload(
  id: 'long',
  name: _longName,
  description: List.filled(24, 'Description').join(),
  script: 'STRING ${List.filled(180, 'hello').join()}',
  tags: [List.filled(24, 'tag').join()],
  parameters: [_longParameter],
  isBuiltin: false,
);

void main() {
  testWidgets('execution settings distinguish script pauses from keyboard timing', (tester) async {
    await _pumpScreen(tester, const SettingsScreen(), size: const Size(390, 740));
    await tester.enterText(find.byType(TextField), 'typing');
    await tester.pumpAndSettle();
    await tester.tap(find.text('Execution & Typing'));
    await tester.pumpAndSettle();
    expect(find.text('Script pauses'), findsOneWidget);
    expect(find.text('Keyboard timing'), findsOneWidget);
    await tester.dragUntilVisible(find.text('Keyboard reliability'), find.byType(Scrollable).last, const Offset(0, -180));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Keyboard reliability'));
    await tester.pumpAndSettle();
    expect(find.text('Direct USB report wait'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('USB storage image size can be chosen from Settings', (tester) async {
    final fake = _FakeStorageLootService(storage: const StorageOverview.empty());
    await _pumpScreen(
      tester,
      const SettingsScreen(),
      size: const Size(390, 740),
      storageLoot: fake,
    );
    await tester.enterText(find.byType(TextField), 'USB storage');
    await tester.pumpAndSettle();
    await tester.tap(
      find.byWidgetPredicate(
        (widget) => widget is Text && widget.data == 'USB storage',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('Image size'), findsOneWidget);
    expect(find.text('64.0 MB'), findsOneWidget);
    expect(find.text('Not created'), findsOneWidget);
    await tester.tap(find.text('Image size'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('256 MB'));
    await tester.pumpAndSettle();
    expect(fake.requestedSizes, <int>[268435456]);
    expect(tester.takeException(), isNull);
  });

  testWidgets('USB storage settings surface a load failure', (tester) async {
    final fake = _FakeStorageLootService(
      storage: const StorageOverview.empty(),
      fail: true,
    );
    await _pumpScreen(
      tester,
      const SettingsScreen(),
      size: const Size(390, 740),
      storageLoot: fake,
    );
    await tester.enterText(find.byType(TextField), 'USB storage');
    await tester.pumpAndSettle();
    await tester.tap(
      find.byWidgetPredicate(
        (widget) => widget is Text && widget.data == 'USB storage',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('Unavailable'), findsOneWidget);
    expect(find.text('Could not load'), findsOneWidget);
    expect(find.byIcon(Icons.refresh), findsOneWidget);
  });

  testWidgets('Bluetooth settings edit the advertised name', (tester) async {
    final settings = _Settings();
    await _pumpScreen(
      tester,
      const SettingsScreen(),
      size: const Size(390, 740),
      settings: settings,
    );
    await tester.enterText(find.byType(TextField), 'Bluetooth');
    await tester.pumpAndSettle();
    await tester.tap(
      find.byWidgetPredicate(
        (widget) => widget is Text && widget.data == 'Bluetooth device',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('Advertised name'), findsOneWidget);
    expect(find.text('TapDucky'), findsOneWidget);
    await tester.tap(find.text('Advertised name'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField), 'Ducky Pen');
    await tester.tap(find.text('Save'));
    await tester.pumpAndSettle();
    expect(settings.state.requireValue.bleAdvertisedName, 'Ducky Pen');
    expect(find.text('Ducky Pen'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('USB & HID settings hold layout, controller, and identity', (
    tester,
  ) async {
    await _pumpScreen(tester, const SettingsScreen(), size: const Size(390, 740));
    await tester.enterText(find.byType(TextField), 'identity');
    await tester.pumpAndSettle();
    await tester.tap(
      find.byWidgetPredicate(
        (widget) => widget is Text && widget.data == 'USB & HID',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('Keyboard layout'), findsOneWidget);
    expect(find.text('USB controller'), findsOneWidget);
    expect(find.text('USB identity'), findsOneWidget);
    expect(find.text('TapDucky default · 0x1D6B:0x0104'), findsOneWidget);
    expect(find.text('Arm session'), findsNothing);
    expect(find.text('Disarm session'), findsNothing);
    expect(find.text('Device diagnostics'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('USB identity picker applies a product to the USB gadget', (
    tester,
  ) async {
    final layouts = _Layouts();
    await _pumpScreen(
      tester,
      const SettingsScreen(),
      size: const Size(390, 740),
      layouts: layouts,
      usbDb: _UsbReferenceDb(),
    );
    await tester.enterText(find.byType(TextField), 'identity');
    await tester.pumpAndSettle();
    await tester.tap(
      find.byWidgetPredicate(
        (widget) => widget is Text && widget.data == 'USB & HID',
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('USB identity'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField), 'sample adapter');
    await tester.pump(const Duration(milliseconds: 300));
    await tester.pumpAndSettle();
    expect(find.text('USB Adapter'), findsOneWidget);
    expect(find.textContaining('0x1234:0xABCD'), findsWidgets);
    await tester.tap(find.text('USB Adapter'));
    await tester.pumpAndSettle();
    expect(find.text('USB identity updated'), findsOneWidget);
    expect(find.text('Sample · USB Adapter · 0x1234:0xABCD'), findsOneWidget);
    final settings = layouts.state.requireValue;
    expect(settings.defaultVid, '0x1234');
    expect(settings.defaultPid, '0xABCD');
    expect(settings.defaultManufacturer, 'Sample');
    expect(settings.defaultProduct, 'USB Adapter');
    expect(tester.takeException(), isNull);
  });

  testWidgets('Advanced settings keep presets and shortcuts only', (
    tester,
  ) async {
    await _pumpScreen(
      tester,
      const AdvancedSettingsScreen(),
      size: const Size(320, 640),
    );
    expect(find.text('Keyboard layout'), findsNothing);
    expect(find.text('USB controller'), findsNothing);
    expect(find.text('USB ID reference'), findsNothing);
    expect(find.text('Add preset'), findsNothing);
    await tester.scrollUntilVisible(find.text('Command presets'), 160);
    await tester.tap(find.text('Command presets'));
    await tester.pumpAndSettle();
    expect(find.text('Add preset'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('settings opens and searches the offline DuckyScript reference', (
    tester,
  ) async {
    await _pumpScreen(tester, const SettingsScreen(), size: const Size(375, 740));
    await tester.enterText(find.byType(TextField), 'syntax');
    await tester.pumpAndSettle();
    await tester.tap(find.text('DuckyScript reference'));
    await tester.pumpAndSettle();

    final search = find.widgetWithText(TextField, 'Search commands and variables');
    await tester.enterText(search, r'$_random_uint16');
    await tester.pumpAndSettle();
    expect(find.textContaining(r'$_RANDOM_UINT16', findRichText: true), findsWidgets);

    for (final query in [
      r'$_HOST_OS',
      'KEYCODE',
      'WAIT_FOR_STORAGE_INACTIVITY',
      'IF_DEFINED_TRUE',
      'Low-level HID',
    ]) {
      await tester.enterText(search, query);
      await tester.pumpAndSettle();
      expect(
        find.text('No matching entries.'),
        findsNothing,
        reason: 'reference search should find $query',
      );
    }

    await tester.enterText(search, 'zz-no-such-entry');
    await tester.pumpAndSettle();
    expect(find.text('No matching entries.'), findsOneWidget);
    await tester.tap(find.byTooltip('Clear search'));
    await tester.pumpAndSettle();
    expect(find.text('No matching entries.'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('execution settings show when Android rejects a change', (tester) async {
    await _pumpScreen(tester, const SettingsScreen(), size: const Size(390, 740), settings: _RejectingKeyboardSettings());
    await tester.enterText(find.byType(TextField), 'typing');
    await tester.pumpAndSettle();
    await tester.tap(find.text('Execution & Typing'));
    await tester.pumpAndSettle();
    tester.widgetList<Slider>(find.byType(Slider)).elementAt(1).onChanged!(2);
    await tester.pumpAndSettle();
    expect(find.text('Could not apply the change. Try again.'), findsOneWidget);
    expect(tester.widgetList<Slider>(find.byType(Slider)).elementAt(1).value, 1);
    expect(tester.takeException(), isNull);
  });

  testWidgets('syntax help opens internal variable support at large text', (tester) async {
    await _pumpScreen(tester, const PayloadEditorScreen(), size: const Size(320, 568));
    await tester.tap(find.byTooltip('Syntax'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Internal variables').hitTestable());
    await tester.pumpAndSettle();
    expect(find.text('Hak5 variables'), findsOneWidget);
    expect(find.text('Writable (23)'), findsOneWidget);
    expect(find.text('Unavailable (0)'), findsOneWidget);
    await tester.tap(find.text('Read-only (26)'));
    await tester.pumpAndSettle();
    expect(find.text(r'$_CURRENT_ATTACKMODE'), findsOneWidget);
    expect(find.textContaining('Reports OFF, HID, storage'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('button prompt keeps Continue and Stop visible at large text', (tester) async {
    final execution = _WaitingExecution();
    await _pumpScreen(
      tester,
      const Scaffold(bottomNavigationBar: TaskBar()),
      size: const Size(320, 568),
      execution: execution,
    );

    expect(find.text('Stop').hitTestable(), findsOneWidget);
    await tester.tap(find.text('Continue').hitTestable());
    await tester.pumpAndSettle();
    expect(execution.confirmedPrompt, 'prompt');
    expect(find.text('Continue'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('task bar grows and keeps actions reachable', (tester) async {
    await _pumpScreen(
      tester,
      const Scaffold(bottomNavigationBar: TaskBar()),
      size: const Size(320, 568),
    );

    await tester.tap(find.text('Execution'));
    await tester.pumpAndSettle();

    expect(find.text('Logs').hitTestable(), findsOneWidget);
    expect(
      tester
          .getSize(
            find
                .ancestor(of: find.text('Logs'), matching: find.byType(InkWell))
                .first,
          )
          .height,
      greaterThanOrEqualTo(48),
    );
    expect(tester.takeException(), isNull);
  });

  testWidgets('empty library brings Create into the first viewport', (
    tester,
  ) async {
    await _pumpScreen(
      tester,
      const Scaffold(body: PayloadsScreen(), bottomNavigationBar: TaskBar()),
      size: const Size(320, 568),
    );

    final create = find.text('Create Payload');
    expect(create, findsOneWidget);
    expect(tester.getRect(create).bottom, lessThan(490));
    expect(find.text('Import from Clipboard'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Arm picker stays usable at large text and short height', (
    tester,
  ) async {
    await _pumpScreen(
      tester,
      const DashboardScreen(),
      size: const Size(640, 280),
    );

    await tester.tap(find.text('Arm Session'));
    await tester.pumpAndSettle();

    final sheet = find.byType(BottomSheet);
    final bluetooth = find.widgetWithText(
      RadioListTile<GadgetProfileType>,
      'Bluetooth',
    );
    final confirm = find.widgetWithText(FilledButton, 'Arm');
    await Scrollable.ensureVisible(tester.element(bluetooth));
    await tester.pumpAndSettle();
    expect(tester.getSize(bluetooth).height, greaterThanOrEqualTo(48));
    expect(tester.getSize(sheet).width, greaterThanOrEqualTo(600));
    expect(confirm.hitTestable(), findsOneWidget);

    await tester.tap(bluetooth);
    await tester.pumpAndSettle();
    final selected = tester.widget<RadioGroup<GadgetProfileType>>(
      find.byType(RadioGroup<GadgetProfileType>),
    );
    expect(selected.groupValue, GadgetProfileType.bluetooth);

    await tester.tap(find.byTooltip('Close'));
    await tester.pumpAndSettle();
    expect(sheet, findsNothing);
    expect(find.text('Arm Session'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Arm restores the last choice and commits only on confirmation', (
    tester,
  ) async {
    final hid = _HidStatus();
    final settings = _Settings(lastProfileType: 'keyboard');
    await _pumpScreen(
      tester,
      const DashboardScreen(),
      size: const Size(320, 568),
      hid: hid,
      settings: settings,
    );

    await tester.tap(find.text('Arm Session'));
    await tester.pumpAndSettle();
    final group = find.byType(RadioGroup<GadgetProfileType>);
    expect(
      tester.widget<RadioGroup<GadgetProfileType>>(group).groupValue,
      GadgetProfileType.usb,
    );

    final bluetooth = find.widgetWithText(
      RadioListTile<GadgetProfileType>,
      'Bluetooth',
    );
    await tester.ensureVisible(bluetooth);
    await tester.tap(bluetooth);
    await tester.pumpAndSettle();
    expect(hid.armedProfile, isNull);
    expect(settings.savedProfile, 'keyboard');

    await tester.tap(find.widgetWithText(FilledButton, 'Arm'));
    await tester.pumpAndSettle();
    expect(hid.armedProfile, 'ble');
    expect(settings.savedProfile, 'bluetooth');
    expect(find.text('Disarm'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('armed session shows its USB host OS at large text size', (
    tester,
  ) async {
    final hid = _HidStatus();
    await _pumpScreen(
      tester,
      const DashboardScreen(),
      size: const Size(320, 568),
      hid: hid,
    );

    hid.connectHost();
    await tester.pumpAndSettle();

    expect(find.text('Host OS · Windows'), findsOneWidget);
    expect(
      find.byTooltip('Automatically inferred from the connected host'),
      findsOneWidget,
    );
    expect(find.byIcon(Icons.usb), findsWidgets);

    hid.connectHost(ready: false, detectionAvailable: false);
    await tester.pumpAndSettle();
    expect(find.text('USB host connected · HID pending'), findsOneWidget);
    expect(find.byIcon(Icons.usb), findsWidgets);
    expect(find.text('Host OS · Detection unavailable'), findsOneWidget);
    expect(find.text('Host OS · Windows'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('armed Bluetooth session shows its inferred host OS', (
    tester,
  ) async {
    final hid = _HidStatus();
    await _pumpScreen(
      tester,
      const DashboardScreen(),
      size: const Size(320, 568),
      hid: hid,
    );

    hid.connectBle(detecting: true);
    await tester.pumpAndSettle();
    expect(find.text('Detecting host OS…'), findsOneWidget);
    expect(find.text('Test PC (AA:BB:CC:DD:EE:FF)'), findsOneWidget);
    expect(find.byIcon(Icons.bluetooth_connected), findsOneWidget);
    expect(find.byIcon(Icons.bluetooth), findsOneWidget);

    hid.connectBle();
    await tester.pumpAndSettle();
    expect(find.text('Host OS · Windows'), findsOneWidget);
    expect(find.byIcon(Icons.bluetooth_connected), findsOneWidget);
    expect(find.byIcon(Icons.usb), findsNothing);
    expect(
      find.byTooltip('Automatically inferred from the connected host'),
      findsOneWidget,
    );
    expect(tester.takeException(), isNull);
  });

  testWidgets('playing a recent payload fits its long title beside progress', (
    tester,
  ) async {
    final hid = _HidStatus();
    await _pumpScreen(
      tester,
      const DashboardScreen(),
      size: const Size(320, 568),
      hid: hid,
      payloads: [_longPayload],
      execution: _RunningExecution(),
    );
    hid.connectHost();
    await tester.pumpAndSettle();

    final run = find.byTooltip('Run');
    final scrollable = find.byType(Scrollable);
    await tester.scrollUntilVisible(run, 180, scrollable: scrollable);
    await Scrollable.ensureVisible(tester.element(run), alignment: 0.5);
    await tester.pumpAndSettle();
    await tester.tap(run.hitTestable());
    await tester.pumpAndSettle();
    tester.state<ScrollableState>(scrollable).position.jumpTo(0);
    await tester.pumpAndSettle();

    expect(find.text('25%'), findsOneWidget);
    expect(
      tester.widgetList<Text>(find.text(_longPayload.name))
          .any((text) => text.maxLines == 2 && text.overflow == TextOverflow.ellipsis),
      isTrue,
    );
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'schedule picker handles long names and keeps overrides per payload',
    (tester) async {
      final alternate = _longPayload.copyWith(
        id: 'alternate',
        name: '${_longName}UniqueAlternate',
        parameters: const [
          PayloadParameter(
            key: 'shared',
            label: 'Alternate parameter',
            type: 'text',
            defaultValue: 'Alternate default',
            description: '',
            required: false,
          ),
        ],
      );
      await _pumpScreen(
        tester,
        const ScheduleEditorScreen.newTask(),
        size: const Size(320, 568),
        payloads: [_longPayload, alternate],
      );

      expect(find.text(_longName).hitTestable(), findsOneWidget);
      final scheduleScroll = find.byType(Scrollable).first;
      final firstParameter = find.byWidgetPredicate(
        (widget) =>
            widget is TextField && widget.controller?.text == 'First default',
      );
      await tester.scrollUntilVisible(
        firstParameter,
        220,
        scrollable: scheduleScroll,
      );
      await tester.enterText(firstParameter, 'Schedule override');
      await tester.testTextInput.receiveAction(TextInputAction.done);
      await tester.pumpAndSettle();
      final picker = find.widgetWithText(OutlinedButton, 'Payload');
      await tester.scrollUntilVisible(picker, -240, scrollable: scheduleScroll);
      await Scrollable.ensureVisible(tester.element(picker), alignment: 0.2);
      await tester.pumpAndSettle();
      expect(picker.hitTestable(), findsOneWidget);
      await tester.tap(picker);
      await tester.pumpAndSettle();
      expect(find.text('Choose payload'), findsOneWidget);
      await tester.enterText(find.byType(TextField).first, 'UniqueAlternate');
      await tester.pumpAndSettle();
      expect(find.text(_longName), findsNothing);
      await tester.tap(find.text(alternate.name));
      await tester.pumpAndSettle();
      expect(find.text(alternate.name), findsOneWidget);
      final alternateParameter = find.byWidgetPredicate(
        (widget) =>
            widget is TextField &&
            widget.controller?.text == 'Alternate default',
      );
      await tester.scrollUntilVisible(
        alternateParameter,
        220,
        scrollable: scheduleScroll,
      );
      expect(find.text('Schedule override'), findsNothing);
      expect(alternateParameter, findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('payload preview and actions fit with long text', (tester) async {
    await _pumpScreen(
      tester,
      const PayloadsScreen(),
      size: const Size(320, 568),
      payloads: [_longPayload],
    );
    final list = find
        .byWidgetPredicate(
          (widget) =>
              widget is Scrollable &&
              widget.axisDirection == AxisDirection.down,
        )
        .first;
    await tester.scrollUntilVisible(
      find.text(_longName),
      140,
      scrollable: list,
    );
    await tester.ensureVisible(find.byTooltip('Expand preview'));
    await tester.tap(find.byTooltip('Expand preview'));
    await tester.pumpAndSettle();
    expect(find.byType(DuckyScriptText), findsOneWidget);
    final menu = find.byType(PopupMenuButton<VoidCallback>);
    await tester.scrollUntilVisible(menu, 160, scrollable: list);
    await Scrollable.ensureVisible(tester.element(menu), alignment: 0.5);
    await tester.pumpAndSettle();
    await tester.tap(menu);
    await tester.pumpAndSettle();
    expect(find.text('Duplicate'), findsOneWidget);
    expect(find.text('Export'), findsOneWidget);
    expect(find.text('Delete'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'parameter editor keeps Save reachable with a keyboard and large text',
    (tester) async {
      await _pumpScreen(
        tester,
        const PayloadEditorScreen(),
        size: const Size(320, 568),
      );
      await tester.tap(find.text('Parameters'));
      await tester.pumpAndSettle();
      final add = find.text('Add');
      await tester.tap(add);
      await tester.pumpAndSettle();
      expect(find.text('Add parameter'), findsOneWidget);
      final form = find.byType(Form).last;
      final save = find.widgetWithText(TextButton, 'Save');
      await tester.tap(save);
      await tester.pumpAndSettle();
      expect(find.text('Enter a key'), findsOneWidget);

      final fields = find.descendant(
        of: form,
        matching: find.byType(TextFormField),
      );
      await tester.enterText(fields.at(0), 'GREETING');
      tester.view.viewInsets = const FakeViewPadding(bottom: 260);
      addTearDown(tester.view.resetViewInsets);
      await tester.pumpAndSettle();
      expect(save.hitTestable(), findsOneWidget);

      await tester.ensureVisible(fields.at(1));
      await tester.enterText(fields.at(1), 'Greeting');
      await tester.tap(save);
      await tester.pumpAndSettle();
      tester.view.resetViewInsets();
      await tester.pumpAndSettle();
      expect(find.text('Add parameter'), findsNothing);
      final edit = find.byTooltip('Edit parameter');
      await tester.scrollUntilVisible(
        edit,
        160,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.ensureVisible(edit);
      await tester.pumpAndSettle();
      await tester.tap(edit);
      await tester.pumpAndSettle();
      expect(find.text('Edit parameter'), findsOneWidget);
      expect(find.text('Greeting'), findsOneWidget);
      await tester.tap(find.byTooltip('Close'));
      await tester.pumpAndSettle();
      expect(find.text('Greeting'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('imported parameters with a legacy type open for editing', (
    tester,
  ) async {
    await _pumpScreen(
      tester,
      PayloadEditorScreen(payloadId: _longPayload.id),
      size: const Size(320, 568),
      payloads: [_longPayload],
    );

    await tester.tap(find.text('Details'));
    await tester.pumpAndSettle();
    expect(
      find.byWidgetPredicate(
        (widget) =>
            widget is TextFormField && widget.controller?.text == _longName,
      ),
      findsOneWidget,
    );
    await tester.tap(find.text('Parameters'));
    await tester.pumpAndSettle();
    final edit = find.byTooltip('Edit parameter');
    await tester.ensureVisible(edit);
    await tester.pumpAndSettle();
    await tester.tap(edit);
    await tester.pumpAndSettle();

    expect(find.text('Edit parameter'), findsOneWidget);
    final type = tester.widget<DropdownButtonFormField<String>>(
      find.byType(DropdownButtonFormField<String>),
    );
    expect(type.initialValue, 'string');
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'new payload starts in the code editor and keeps edits across tabs',
    (tester) async {
      await _pumpScreen(
        tester,
        const PayloadEditorScreen(),
        size: const Size(320, 568),
      );
      final editor = find.byKey(const ValueKey('payload-script-editor'));
      expect(editor.hitTestable(), findsOneWidget);
      expect(find.byTooltip('Syntax').hitTestable(), findsOneWidget);
      expect(find.text('Name'), findsNothing);

      await tester.enterText(editor, 'STRING hello');
      await tester.pump(const Duration(milliseconds: 650));
      tester.view.viewInsets = const FakeViewPadding(bottom: 225);
      addTearDown(tester.view.resetViewInsets);
      await tester.pumpAndSettle();
      expect(find.text('Save').hitTestable(), findsOneWidget);
      await tester.tap(find.text('Save'));
      await tester.pumpAndSettle();
      expect(find.text('Enter a name'), findsOneWidget);
      await tester.tap(find.text('Script'));
      await tester.pumpAndSettle();
      final field = tester.widget<TextFormField>(editor);
      expect(field.controller!.text, 'STRING hello');
      expect(field.controller, isA<DuckyScriptEditingController>());
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('payload editor shows Android expression diagnostics', (tester) async {
    const channel = MethodChannel('org.kaijinlab.tap_ducky/gadget');
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'validateDuckyScript') {
        return {
          'message': 'Missing closing parenthesis in expression',
          'line': 2,
        };
      }
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));

    await _pumpScreen(tester, const PayloadEditorScreen(), size: const Size(420, 900));
    await tester.enterText(
      find.byKey(const ValueKey('payload-script-editor')),
      'REM sample\nDELAY (100 + 20',
    );
    await tester.pump(const Duration(milliseconds: 500));
    await tester.pump(const Duration(milliseconds: 600));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Show validation issues'));
    await tester.pumpAndSettle();
    expect(find.text('Line 2'), findsOneWidget);
    expect(find.text('Missing closing parenthesis in expression'), findsOneWidget);
  });

  testWidgets('payload editor refreshes estimates after timing and layout settings change', (tester) async {
    const channel = MethodChannel('org.kaijinlab.tap_ducky/gadget');
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    final estimates = <Map<dynamic, dynamic>>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method != 'estimateDuckyScriptDuration') return null;
      estimates.add(call.arguments as Map<dynamic, dynamic>);
      return 100;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    final settings = _Settings();
    final layouts = _Layouts();
    await _pumpScreen(tester, const PayloadEditorScreen(), size: const Size(420, 900), settings: settings, layouts: layouts);
    await tester.enterText(find.byKey(const ValueKey('payload-script-editor')), 'STRING hello');
    await tester.pump(const Duration(milliseconds: 500));
    await tester.pump(const Duration(milliseconds: 600));
    expect(estimates.single['keyboardLayoutId'], 0);

    settings.updateTiming(keys: 2);
    await tester.pump(const Duration(milliseconds: 600));
    expect(estimates, hasLength(2));

    settings.updateTiming(pauses: 2);
    layouts.select('fr');
    await tester.pump(const Duration(milliseconds: 600));
    expect(estimates, hasLength(3));
    expect(estimates.last['keyboardLayoutId'], 10);
    expect(estimates.last['delayMultiplier'], 2);
  });

  testWidgets('schedule cards wrap long labels and metadata', (tester) async {
    await _pumpScreen(
      tester,
      const ScheduleScreen(),
      size: const Size(320, 568),
      payloads: [_longPayload],
      tasks: [
        ScheduledTask(
          id: 'schedule',
          payloadId: _longPayload.id,
          name: _longName,
          enabled: true,
          trigger: 'app_foreground',
          params: const {},
          createdAt: DateTime(2026),
          windowStart: '09:00',
          windowEnd: '20:00',
          lastRunAt: DateTime(2026, 9, 20, 23, 30),
        ),
      ],
    );
    final delete = find.widgetWithIcon(OutlinedButton, Icons.delete);
    await tester.scrollUntilVisible(delete, 160);
    await tester.pumpAndSettle();
    expect(delete.hitTestable(), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('console and event tabs remain available without payloads', (tester) async {
    await _pumpScreen(tester, const ExecuteScreen(), size: const Size(320, 568));
    expect(find.text('No payloads available'), findsOneWidget);
    final console = find.text('Console and live events');
    await tester.scrollUntilVisible(console.hitTestable(), 150);
    await tester.pumpAndSettle();
    await tester.tap(console);
    await tester.pumpAndSettle();

    final events = find.widgetWithText(Tab, 'Events');
    await tester.ensureVisible(events);
    await tester.pumpAndSettle();
    expect(find.widgetWithText(Tab, 'Console'), findsOneWidget);
    await tester.tap(events);
    await tester.pumpAndSettle();
    expect(find.text('No events yet'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('console controls fit at large text size', (tester) async {
    await _pumpScreen(
      tester,
      const ExecuteScreen(),
      size: const Size(320, 568),
      payloads: const [
        Payload(
          id: 'hello',
          name: 'Hello world',
          description: '',
          script: 'STRING hello world',
          tags: [],
          parameters: [],
          isBuiltin: false,
        ),
      ],
    );

    final run = find.text('Run Payload');
    expect(tester.getRect(run).bottom, lessThan(568));
    expect(
      tester.getRect(run).bottom,
      lessThan(tester.getRect(find.text('Script pauses')).top),
    );
    final console = find.text('Console and live events');
    await tester.scrollUntilVisible(console.hitTestable(), 160);
    await tester.pumpAndSettle();
    expect(find.text('Command'), findsNothing);
    await tester.tap(console);
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('Command'), 180, scrollable: find.byType(Scrollable).first);
    final send = find.widgetWithIcon(IconButton, Icons.send);
    await tester.ensureVisible(send);
    await tester.pumpAndSettle();
    expect(send.hitTestable(), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
