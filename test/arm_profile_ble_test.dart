import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:tap_ducky/widgets/arm_profile_sheet.dart';

void main() {
  testWidgets('the arm sheet offers USB and Bluetooth', (tester) async {
    await tester.pumpWidget(
      ProviderScope(
        child: MaterialApp(
          home: Builder(
            builder: (context) => Scaffold(
              body: Center(
                child: FilledButton(
                  onPressed: () => showArmProfileSheet(
                    context,
                    initialSelection: GadgetProfileType.usb,
                  ),
                  child: const Text('Open'),
                ),
              ),
            ),
          ),
        ),
      ),
    );

    await tester.tap(find.text('Open'));
    await tester.pumpAndSettle();

    expect(find.text('USB'), findsOneWidget);
    expect(find.text('Bluetooth'), findsOneWidget);
    expect(find.byType(RadioListTile<GadgetProfileType>), findsNWidgets(2));

    await tester.tap(find.text('Bluetooth'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Arm'));
    await tester.pumpAndSettle();

    expect(find.text('Arm'), findsNothing);
    expect(find.text('Open'), findsOneWidget);
  });
}
