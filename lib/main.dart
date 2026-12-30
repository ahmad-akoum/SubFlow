import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

void main() {
  LicenseRegistry.addLicense(() async* {
    for (final name in [
      'Android NDK toolchain notices',
      'Offline models',
      'ONNX Runtime',
      'ONNX Runtime third-party notices',
      'ONNX Runtime static third-party notices',
      'SentencePiece',
      'SentencePiece third-party notices',
      'Sherpa-ONNX',
      'Sherpa-ONNX transitive notices',
      'whisper.cpp',
    ]) {
      yield LicenseEntryWithLineBreaks([
        name,
        if (name == 'Sherpa-ONNX') 'Helsinki-NLP OPUS-MT',
      ], await rootBundle.loadString('assets/licenses/$name.txt'));
    }
  });
  runApp(const SubFlowApp());
}

class SubFlowApp extends StatelessWidget {
  const SubFlowApp({super.key});

  @override
  Widget build(BuildContext context) {
    const seed = Color(0xFF176A5B);
    return MaterialApp(
      title: 'SubFlow',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(colorSchemeSeed: seed, useMaterial3: true),
      darkTheme: ThemeData(
        colorSchemeSeed: seed,
        brightness: Brightness.dark,
        useMaterial3: true,
      ),
      home: const Controls(),
    );
  }
}

class Controls extends StatefulWidget {
  const Controls({super.key});

  @override
  State<Controls> createState() => _ControlsState();
}

class _ControlsState extends State<Controls> {
  static const native = MethodChannel('dev.subflow/control');
  static const events = EventChannel('dev.subflow/status');

  late final StreamSubscription<dynamic> _subscription;
  Map<Object?, Object?> _status = {};
  Map<String, String> _languages = const {'pt': 'Portuguese (Brazil)'};
  String? _error;
  double? _draftFont;
  double? _draftOpacity;

  @override
  void initState() {
    super.initState();
    _subscription = events.receiveBroadcastStream().listen(
      (value) {
        if (mounted && value is Map) {
          setState(() => _status = Map<Object?, Object?>.from(value));
        }
      },
      onError: (Object error) {
        if (mounted) setState(() => _error = 'Android status is unavailable.');
      },
    );
    unawaited(_loadLanguages());
  }

  Future<void> _loadLanguages() async {
    try {
      final options = await native.invokeMapMethod<String, String>('languages');
      if (mounted && options != null) setState(() => _languages = options);
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error = error.message);
    }
  }

  @override
  void dispose() {
    unawaited(_subscription.cancel());
    super.dispose();
  }

  Future<void> _perform(String method, [Map<String, Object?>? args]) async {
    if (_error != null) setState(() => _error = null);
    try {
      await native.invokeMethod<void>(method, args);
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error = error.message);
    }
  }

  Future<void> _chooseApp() async {
    try {
      final result = await native.invokeListMethod<dynamic>('apps');
      if (result == null || !mounted) return;
      final apps = result
          .whereType<Map>()
          .map((item) => Map<String, String>.from(item))
          .toList();
      var query = '';
      final picked = await showModalBottomSheet<Map<String, String>>(
        context: context,
        useSafeArea: true,
        isScrollControlled: true,
        builder: (context) => Padding(
          padding: EdgeInsets.only(
            bottom: MediaQuery.viewInsetsOf(context).bottom,
          ),
          child: StatefulBuilder(
            builder: (context, update) {
              final matches = apps
                  .where((app) => app['label']!.toLowerCase().contains(query))
                  .toList();
              return SizedBox(
                height: 400,
                child: Column(
                  children: [
                    Padding(
                      padding: const EdgeInsets.fromLTRB(20, 16, 20, 4),
                      child: TextField(
                        decoration: const InputDecoration(
                          labelText: 'Find a playback app',
                        ),
                        onChanged: (value) =>
                            update(() => query = value.trim().toLowerCase()),
                      ),
                    ),
                    Expanded(
                      child: matches.isEmpty
                          ? const Center(child: Text('No matching apps'))
                          : ListView.builder(
                              keyboardDismissBehavior:
                                  ScrollViewKeyboardDismissBehavior.onDrag,
                              itemCount: matches.length,
                              itemBuilder: (context, index) {
                                final app = matches[index];
                                return ListTile(
                                  title: Text(app['label']!),
                                  onTap: () => Navigator.pop(context, app),
                                );
                              },
                            ),
                    ),
                  ],
                ),
              );
            },
          ),
        ),
      );
      if (mounted && picked != null) {
        await _perform('settings', {
          'playbackId': picked['id'],
          'playbackLabel': picked['label'],
        });
      }
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error = error.message);
    }
  }

  @override
  Widget build(BuildContext context) {
    final session = _status['session'] as String? ?? 'idle';
    final model = _status['model'] as String? ?? 'checking';
    final monitoring = session == 'listening' || session == 'waiting';
    final idle = session == 'idle';
    final font = _draftFont ?? (_status['font'] as int? ?? 22).toDouble();
    final opacity =
        _draftOpacity ?? (_status['opacity'] as int? ?? 78).toDouble();
    final subtitleCount = (_status['subtitleCount'] as int? ?? 3).clamp(1, 5);
    final language = _status['language'] as String? ?? 'pt';
    final selectedLanguage = _languages.containsKey(language) ? language : 'pt';
    final size = _status['size'] as int? ?? 0;
    final progress = _status['progress'] as int? ?? 0;
    final supportsSingle = _status['singleApp'] == true;
    final single = supportsSingle && _status['single'] == true;
    final appId = _status['playbackId'] as String?;
    final error =
        _error ?? _status['sessionMessage'] ?? _status['modelMessage'];
    final theme = Theme.of(context);
    final languageKeys = [
      if (_languages.containsKey('auto')) 'auto',
      'pt',
      ...(_languages.keys.where((key) => key != 'pt' && key != 'auto').toList()
        ..sort((a, b) => _languages[a]!.compareTo(_languages[b]!))),
    ];

    return Scaffold(
      appBar: AppBar(
        title: const Text('SubFlow'),
        centerTitle: false,
        titleSpacing: 20,
        actions: [
          IconButton(
            tooltip: 'Licenses',
            icon: const Icon(Icons.info_outline),
            onPressed: () =>
                showLicensePage(context: context, applicationName: 'SubFlow'),
          ),
        ],
      ),
      body: SafeArea(
        top: false,
        child: Center(
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 540),
            child: ListView(
              padding: const EdgeInsets.fromLTRB(20, 8, 20, 28),
              children: [
                Row(
                  children: [
                    Icon(
                      monitoring
                          ? Icons.graphic_eq
                          : Icons.closed_caption_outlined,
                      color: theme.colorScheme.primary,
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Semantics(
                        liveRegion: true,
                        child: Text(switch (session) {
                          'authorizing' => 'Waiting for Android authorization',
                          'starting' => 'Starting translation',
                          'listening' => 'Listening to playback',
                          'waiting' => 'Waiting for playback audio',
                          'stopping' => 'Stopping translation',
                          _ => 'Translation stopped',
                        }, style: theme.textTheme.titleMedium),
                      ),
                    ),
                  ],
                ),
                if (session == 'waiting')
                  const Padding(
                    padding: EdgeInsets.only(top: 6),
                    child: Text(
                      'Resume playback to continue. Some apps restrict audio capture.',
                    ),
                  ),
                if (error != null)
                  Padding(
                    padding: const EdgeInsets.only(top: 8),
                    child: Text(
                      error.toString(),
                      style: TextStyle(color: theme.colorScheme.error),
                    ),
                  ),
                SizedBox(height: model == 'ready' ? 4 : 16),
                if (model != 'ready') ...[
                  Text(switch (model) {
                    'downloading' =>
                      size > 0
                          ? 'Downloading model · ${(100 * progress / size).floor().clamp(0, 100)}%'
                          : 'Downloading translation model',
                    'checking' => 'Checking translation model',
                    _ =>
                      size > 0
                          ? 'Offline model download · ${((size - progress).clamp(0, size) / 1000000).ceil()} MB'
                          : 'Download the model for offline translation',
                  }),
                  if (model == 'checking' || model == 'downloading')
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 12),
                      child: LinearProgressIndicator(
                        value: model == 'downloading' && size > 0
                            ? (progress / size).clamp(0.0, 1.0)
                            : null,
                        semanticsLabel: 'Model setup progress',
                      ),
                    )
                  else
                    Align(
                      alignment: Alignment.centerLeft,
                      child: FilledButton.tonal(
                        onPressed: () => _perform('download'),
                        child: Text(
                          model == 'failed'
                              ? 'Retry download'
                              : 'Download model',
                        ),
                      ),
                    ),
                  const SizedBox(height: 12),
                ] else
                  Padding(
                    padding: const EdgeInsets.only(left: 36, bottom: 20),
                    child: Text(
                      'Offline model ready',
                      style: theme.textTheme.bodySmall?.copyWith(
                        color: theme.colorScheme.onSurfaceVariant,
                      ),
                    ),
                  ),
                DropdownButtonFormField<String>(
                  key: ValueKey(selectedLanguage),
                  initialValue: selectedLanguage,
                  isExpanded: true,
                  decoration: InputDecoration(
                    labelText: 'Source language',
                    helperText: selectedLanguage == 'pt'
                        ? 'Output language: English'
                        : 'English output · Experimental offline model',
                    helperMaxLines: 2,
                    border: const OutlineInputBorder(),
                  ),
                  items: [
                    for (final code in languageKeys)
                      DropdownMenuItem(
                        value: code,
                        child: Text(
                          _languages[code]!,
                          overflow: TextOverflow.ellipsis,
                        ),
                      ),
                  ],
                  onChanged: idle
                      ? (value) => _perform('settings', {'language': value})
                      : null,
                ),
                if (supportsSingle) ...[
                  const SizedBox(height: 16),
                  DropdownButtonFormField<bool>(
                    key: ValueKey(single),
                    initialValue: single,
                    isExpanded: true,
                    decoration: const InputDecoration(
                      labelText: 'Playback scope',
                      helperText:
                          'Android sharing permission is used for audio only.',
                      helperMaxLines: 2,
                      border: OutlineInputBorder(),
                    ),
                    items: const [
                      DropdownMenuItem(
                        value: false,
                        child: Text(
                          'Entire screen (recommended)',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                      ),
                      DropdownMenuItem(value: true, child: Text('Single app')),
                    ],
                    onChanged: idle
                        ? (value) =>
                              _perform('settings', {'single': value ?? false})
                        : null,
                  ),
                  if (single) ...[
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      title: Text(
                        _status['playbackLabel'] as String? ??
                            'Choose playback app',
                      ),
                      trailing: const Icon(Icons.chevron_right),
                      enabled: idle,
                      onTap: idle ? _chooseApp : null,
                    ),
                    const Text(
                      'Select the same app in Android’s sharing prompt.',
                    ),
                  ],
                ],
                const SizedBox(height: 16),
                if (_status['overlay'] == false) ...[
                  const Text(
                    'In Android settings, select SubFlow and allow it to display over other apps.',
                  ),
                  OutlinedButton(
                    onPressed: () => _perform('overlayPermission'),
                    child: const Text('Allow floating subtitles'),
                  ),
                ],
                if (_status['notify'] == false)
                  TextButton(
                    onPressed: () => _perform('notifications'),
                    child: const Text('Enable notification controls'),
                  ),
                if (monitoring ||
                    session == 'starting' ||
                    session == 'stopping')
                  FilledButton(
                    onPressed: session == 'stopping'
                        ? null
                        : () => _perform('stop'),
                    child: const Text('Stop translation'),
                  )
                else
                  FilledButton(
                    onPressed:
                        idle &&
                            model == 'ready' &&
                            _status['overlay'] != false &&
                            (!single || appId != null)
                        ? () =>
                              _perform('start', {'app': single ? appId : null})
                        : null,
                    child: const Text('Start translation'),
                  ),
                const SizedBox(height: 20),
                const Divider(),
                const SizedBox(height: 10),
                Text('Subtitle appearance', style: theme.textTheme.titleMedium),
                const SizedBox(height: 12),
                Container(
                  alignment: Alignment.center,
                  padding: const EdgeInsets.all(14),
                  color: theme.colorScheme.surfaceContainerHighest,
                  child: Semantics(
                    label: 'Subtitle appearance preview',
                    child: ExcludeSemantics(
                      child: DecoratedBox(
                        decoration: BoxDecoration(
                          color: const Color(
                            0xff0f0f0f,
                          ).withValues(alpha: opacity / 100),
                          borderRadius: BorderRadius.circular(6),
                        ),
                        child: Padding(
                          padding: const EdgeInsets.symmetric(
                            horizontal: 12,
                            vertical: 7,
                          ),
                          child: Text(
                            'English subtitles',
                            textAlign: TextAlign.center,
                            style: TextStyle(
                              fontSize: font,
                              fontWeight: FontWeight.w500,
                              color: Colors.white,
                              shadows: const [
                                Shadow(
                                  color: Colors.black,
                                  blurRadius: 2,
                                  offset: Offset(0, 1),
                                ),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
                const SizedBox(height: 16),
                _SettingLabel('Font size', '${font.round()} sp'),
                Slider(
                  min: 16,
                  max: 36,
                  divisions: 20,
                  value: font,
                  label: '${font.round()} sp',
                  semanticFormatterCallback: (value) =>
                      'Subtitle font size, ${value.round()} sp',
                  onChanged: (value) {
                    setState(() => _draftFont = value);
                  },
                  onChangeEnd: (value) async {
                    await _perform('settings', {'font': value.round()});
                    if (mounted) setState(() => _draftFont = null);
                  },
                ),
                _SettingLabel('Background opacity', '${opacity.round()}%'),
                Slider(
                  min: 25,
                  max: 100,
                  divisions: 75,
                  value: opacity,
                  label: '${opacity.round()}%',
                  semanticFormatterCallback: (value) =>
                      'Background opacity, ${value.round()} percent',
                  onChanged: (value) {
                    setState(() => _draftOpacity = value);
                  },
                  onChangeEnd: (value) async {
                    await _perform('settings', {'opacity': value.round()});
                    if (mounted) setState(() => _draftOpacity = null);
                  },
                ),
                const SizedBox(height: 8),
                DropdownButtonFormField<int>(
                  key: ValueKey('subtitle-count-$subtitleCount'),
                  initialValue: subtitleCount,
                  decoration: const InputDecoration(
                    labelText: 'Visible subtitles',
                    border: OutlineInputBorder(),
                  ),
                  items: [
                    for (var count = 1; count <= 5; count++)
                      DropdownMenuItem(value: count, child: Text('$count')),
                  ],
                  onChanged: (value) =>
                      _perform('settings', {'subtitleCount': value}),
                ),
                const SizedBox(height: 12),
                const Text('Drag a subtitle while translating to move it.'),
                Align(
                  alignment: Alignment.centerLeft,
                  child: TextButton(
                    onPressed: () =>
                        _perform('settings', {'resetPosition': true}),
                    child: const Text('Reset subtitle position'),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

class _SettingLabel extends StatelessWidget {
  const _SettingLabel(this.label, this.value);
  final String label;
  final String value;
  @override
  Widget build(BuildContext context) {
    return Row(
      children: [
        Expanded(child: Text(label)),
        Text(
          value,
          style: Theme.of(context).textTheme.bodyMedium?.copyWith(
            color: Theme.of(context).colorScheme.onSurfaceVariant,
          ),
        ),
      ],
    );
  }
}
