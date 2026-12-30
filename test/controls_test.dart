import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:subflow/main.dart';

void main() {
  testWidgets('model readiness and session state gate the controls', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(800, 1000);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    const control = MethodChannel('dev.subflow/control');
    const status = MethodChannel('dev.subflow/status');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    final actions = <String>[];
    messenger.setMockMethodCallHandler(status, (_) async => null);
    messenger.setMockMethodCallHandler(control, (call) async {
      if (call.method == 'languages') {
        return {'pt': 'Portuguese', 'es': 'Spanish'};
      }
      actions.add(call.method);
      return null;
    });

    Future<void> emit(
      String model,
      String session, {
      bool single = false,
      bool overlay = true,
      String? appId,
    }) async {
      const codec = StandardMethodCodec();
      await messenger.handlePlatformMessage(
        status.name,
        codec.encodeSuccessEnvelope({
          'model': model,
          'session': session,
          'singleApp': true,
          'single': single,
          'overlay': overlay,
          'playbackId': appId,
          'playbackLabel': appId == null ? null : 'Test player',
        }),
        (_) {},
      );
      await tester.pump();
    }

    await tester.pumpWidget(const SubFlowApp());
    await emit('missing', 'idle');
    await tester.tap(find.text('Download model'));
    expect(actions, contains('download'));
    final start = find.widgetWithText(FilledButton, 'Start translation');
    await tester.ensureVisible(start);
    expect(tester.widget<FilledButton>(start).onPressed, isNull);

    await emit('ready', 'idle');
    await tester.ensureVisible(start);
    await tester.tap(start);
    expect(actions, contains('start'));
    await emit('ready', 'idle', single: true);
    expect(tester.widget<FilledButton>(start).onPressed, isNull);
    expect(find.text('Choose playback app'), findsOneWidget);
    await emit('ready', 'idle', single: true, appId: 'dev.example.test');
    expect(find.text('Test player'), findsOneWidget);
    expect(tester.widget<FilledButton>(start).onPressed, isNotNull);
    await emit('ready', 'idle', overlay: false);
    expect(tester.widget<FilledButton>(start).onPressed, isNull);
    expect(find.text('Allow floating subtitles'), findsOneWidget);
    await emit('ready', 'listening');
    final stop = find.widgetWithText(FilledButton, 'Stop translation');
    await tester.ensureVisible(stop);
    await tester.tap(stop);
    expect(actions, contains('stop'));
  });

  testWidgets(
    'large text keeps the playback and appearance controls reachable',
    (tester) async {
      tester.view.devicePixelRatio = 1;
      tester.view.physicalSize = const Size(320, 640);
      tester.platformDispatcher.textScaleFactorTestValue = 1.8;
      addTearDown(tester.view.resetDevicePixelRatio);
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
      const control = MethodChannel('dev.subflow/control');
      const status = MethodChannel('dev.subflow/status');
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(
        control,
        (call) async => {'pt': 'Portuguese'},
      );
      messenger.setMockMethodCallHandler(status, (_) async => null);
      await tester.pumpWidget(const SubFlowApp());
      await messenger.handlePlatformMessage(
        status.name,
        const StandardMethodCodec().encodeSuccessEnvelope({
          'session': 'idle',
          'model': 'ready',
          'singleApp': true,
          'overlay': true,
        }),
        (_) {},
      );
      await tester.pump();
      await tester.ensureVisible(find.text('Start translation'));
      expect(tester.takeException(), isNull);
      await tester.scrollUntilVisible(
        find.text('Reset subtitle position'),
        220,
        scrollable: find.byType(Scrollable).first,
      );
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'visible subtitle count defaults to three and uses saved setting',
    (tester) async {
      const control = MethodChannel('dev.subflow/control');
      const status = MethodChannel('dev.subflow/status');
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      int? saved;
      messenger.setMockMethodCallHandler(status, (_) async => null);
      messenger.setMockMethodCallHandler(control, (call) async {
        if (call.method == 'languages') return {'pt': 'Portuguese'};
        if (call.method == 'settings') {
          saved = (call.arguments as Map)['subtitleCount'] as int?;
        }
        return null;
      });

      Future<void> emit() async {
        await messenger.handlePlatformMessage(
          status.name,
          const StandardMethodCodec().encodeSuccessEnvelope({
            'session': 'idle',
            'model': 'ready',
            'subtitleCount': saved,
          }),
          (_) {},
        );
        await tester.pump();
      }

      await tester.pumpWidget(const SubFlowApp());
      await emit();
      final defaultCount = find.byKey(const ValueKey('subtitle-count-3'));
      await tester.scrollUntilVisible(defaultCount, 200);
      await tester.ensureVisible(defaultCount);
      await tester.pumpAndSettle();
      await tester.tap(defaultCount);
      await tester.pumpAndSettle();
      await tester.tap(find.text('5').last);
      await tester.pumpAndSettle();
      expect(saved, 5);
      await emit();
      expect(find.byKey(const ValueKey('subtitle-count-5')), findsOneWidget);
    },
  );
}
