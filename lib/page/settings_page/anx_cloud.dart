import 'package:anx_reader/config/shared_preference_provider.dart';
import 'package:anx_reader/l10n/generated/L10n.dart';
import 'package:anx_reader/providers/sync.dart';
import 'package:anx_reader/service/sync/anx_cloud_account.dart';
import 'package:dio/dio.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

enum _AccountMode { login, register, recover }

class AnxCloudPage extends ConsumerStatefulWidget {
  const AnxCloudPage({super.key, this.account});
  final AnxCloudAccount? account;
  @override
  ConsumerState<AnxCloudPage> createState() => _AnxCloudPageState();
}

class _AnxCloudPageState extends ConsumerState<AnxCloudPage> {
  late final _account = widget.account ?? AnxCloudAccount();
  final _form = GlobalKey<FormState>();
  final _scroll = ScrollController();
  final _securityForm = GlobalKey<FormState>();
  late final _endpoint =
      TextEditingController(text: Prefs().anxCloudSyncEndpoint);
  final _username = TextEditingController();
  final _password = TextEditingController();
  final _confirmation = TextEditingController();
  final _newPassword = TextEditingController();
  final _recovery = TextEditingController();
  _AccountMode _mode = _AccountMode.login;
  bool _busy = false;
  String? _status;
  bool _failed = false;
  String? _recoveryCode;
  AnxCloudUsage? _usage;

  @override
  void dispose() {
    for (final controller in [
      _endpoint,
      _username,
      _password,
      _confirmation,
      _newPassword,
      _recovery
    ]) {
      controller.dispose();
    }
    _scroll.dispose();
    super.dispose();
  }

  Future<void> _perform(
      Future<void> Function() operation, String success) async {
    if (_busy) return;
    FocusManager.instance.primaryFocus?.unfocus();
    setState(() {
      _busy = true;
      _status = null;
    });
    try {
      await operation();
      if (!mounted) return;
      setState(() {
        _failed = false;
        _status = success;
        _password.clear();
        _confirmation.clear();
        _newPassword.clear();
        _recovery.clear();
      });
      if (_recoveryCode != null) {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted && _scroll.hasClients) _scroll.jumpTo(0);
        });
      }
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _failed = true;
        _status = _errorMessage(error);
      });
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  String _errorMessage(Object error) {
    final l = L10n.of(context);
    if (error is DioException) {
      final body = error.response?.data;
      final details = body is Map ? body['error'] : null;
      final code = details is Map ? details['code'] : details;
      if (code == 'account_unavailable') return l.anxCloudAccountUnavailable;
      if (code == 'invalid_credentials' || code == 'invalid_recovery') {
        return _mode == _AccountMode.recover
            ? l.anxCloudInvalidRecovery
            : l.anxCloudInvalidCredentials;
      }
      if (code == 'transfer_quota_exceeded') {
        return l.anxCloudTransferQuotaExceeded;
      }
      if (code == 'storage_quota_exceeded' || code == 'quota_exceeded') {
        return l.anxCloudStorageQuotaExceeded;
      }
      if (error.response?.statusCode == 401) return l.anxCloudSessionExpired;
      if (error.response?.statusCode == 429) return l.anxCloudRateLimited;
    }
    if (error is StateError && error.message == 'session_expired') {
      return l.anxCloudSessionExpired;
    }
    if (error is StateError && error.message == 'logout_local') {
      return l.anxCloudLogoutLocal;
    }
    if (error is StateError && error.message == 'wifi_required') {
      return l.webdavOnlyWifi;
    }
    return l.anxCloudRequestFailed;
  }

  String? _validatePassword(String? value) =>
      value != null && value.length >= 12 && value.length <= 128
          ? null
          : L10n.of(context).anxCloudPasswordHelp;

  Widget _passwordField(TextEditingController controller, String label,
          {bool newPassword = false, String? Function(String?)? validator}) =>
      Padding(
          padding: const EdgeInsets.only(top: 16),
          child: TextFormField(
            controller: controller,
            enabled: !_busy,
            obscureText: true,
            autocorrect: false,
            enableSuggestions: false,
            autofillHints: [
              newPassword ? AutofillHints.newPassword : AutofillHints.password
            ],
            decoration: InputDecoration(labelText: label),
            validator: validator,
          ));

  @override
  Widget build(BuildContext context) {
    final l = L10n.of(context);
    final signedIn = _account.hasSession;
    final registering = _mode == _AccountMode.register;
    final recovering = _mode == _AccountMode.recover;
    return Scaffold(
      appBar: AppBar(title: Text(l.anxCloudService)),
      body: Align(
          alignment: Alignment.topCenter,
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 600),
            child: ListView(
                controller: _scroll,
                padding: const EdgeInsets.all(24),
                children: [
                  Text(l.anxCloudScope),
                  const SizedBox(height: 16),
                  Text(l.anxCloudQuotaPolicy),
                  const SizedBox(height: 24),
                  if (_recoveryCode != null) ...[
                    Container(
                        padding: const EdgeInsets.all(16),
                        decoration: BoxDecoration(
                            border: Border.all(
                                color: Theme.of(context).colorScheme.outline)),
                        child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(l.anxCloudRecoveryCode,
                                  style:
                                      Theme.of(context).textTheme.titleMedium),
                              const SizedBox(height: 8),
                              Text(l.anxCloudRecoveryWarning),
                              const SizedBox(height: 16),
                              SelectableText(_recoveryCode!),
                              const SizedBox(height: 8),
                              Wrap(spacing: 8, children: [
                                TextButton(
                                    onPressed: () => Clipboard.setData(
                                        ClipboardData(text: _recoveryCode!)),
                                    child: Text(l.anxCloudCopyRecovery)),
                                TextButton(
                                    onPressed: () =>
                                        setState(() => _recoveryCode = null),
                                    child: Text(l.anxCloudRecoverySaved)),
                              ]),
                            ])),
                    const SizedBox(height: 24),
                  ],
                  if (signedIn) ...[
                    Text(Prefs().anxCloudSyncUsername,
                        style: Theme.of(context).textTheme.titleLarge),
                    const SizedBox(height: 8),
                    SelectableText(Prefs().anxCloudSyncEndpoint),
                    const SizedBox(height: 16),
                    SwitchListTile.adaptive(
                        contentPadding: EdgeInsets.zero,
                        title: Text(l.anxCloudEnableSync),
                        value: Prefs().anxCloudSyncEnabled,
                        onChanged: _busy
                            ? null
                            : (value) => setState(
                                () => Prefs().anxCloudSyncEnabled = value)),
                    FilledButton(
                        onPressed: _busy || !Prefs().anxCloudSyncEnabled
                            ? null
                            : () => _perform(
                                () => ref
                                    .read(syncProvider.notifier)
                                    .syncAnxCloud(),
                                l.anxCloudSyncComplete),
                        child: Text(l.anxCloudSyncNow)),
                    const SizedBox(height: 8),
                    OutlinedButton(
                        onPressed: _busy
                            ? null
                            : () => _perform(() async {
                                  _usage = await _account.usage();
                                }, l.commonSuccess),
                        child: Text(l.anxCloudRefreshUsage)),
                    if (_usage case final usage?)
                      Padding(
                          padding: const EdgeInsets.symmetric(vertical: 16),
                          child: Text(l.anxCloudUsageSummary(
                              (usage.storageBytes / 1000000).toStringAsFixed(2),
                              (usage.storageLimitBytes / 1000000)
                                  .toStringAsFixed(0),
                              (usage.transferBytes / 1000000)
                                  .toStringAsFixed(2),
                              (usage.transferLimitBytes / 1000000)
                                  .toStringAsFixed(0),
                              usage.resetAt
                                  .toIso8601String()
                                  .substring(0, 10)))),
                    ExpansionTile(
                        tilePadding: EdgeInsets.zero,
                        title: Text(l.anxCloudAccountSecurity),
                        children: [
                          Form(
                              key: _securityForm,
                              child: Column(children: [
                                _passwordField(
                                    _password, l.anxCloudCurrentPassword,
                                    validator: (value) =>
                                        value?.isNotEmpty == true
                                            ? null
                                            : l.anxCloudPasswordHelp),
                                _passwordField(
                                    _newPassword, l.anxCloudNewPassword,
                                    newPassword: true,
                                    validator: _validatePassword),
                                _passwordField(_confirmation,
                                    l.cloudBaseReadingSyncConfirmPassword,
                                    newPassword: true,
                                    validator: (value) =>
                                        value == _newPassword.text
                                            ? null
                                            : l.anxCloudPasswordMismatch),
                                const SizedBox(height: 16),
                                Text(l.anxCloudPasswordRevokesSessions),
                                const SizedBox(height: 8),
                                OutlinedButton(
                                    onPressed: _busy
                                        ? null
                                        : () {
                                            if (!_securityForm.currentState!
                                                .validate()) {
                                              return;
                                            }
                                            _perform(
                                                () => _account.changePassword(
                                                    currentPassword:
                                                        _password.text,
                                                    newPassword:
                                                        _newPassword.text),
                                                l.anxCloudPasswordChanged);
                                          },
                                    child: Text(l.anxCloudChangePassword)),
                                const SizedBox(height: 8),
                                OutlinedButton(
                                    onPressed: _busy
                                        ? null
                                        : () {
                                            if (_password.text.isEmpty) {
                                              setState(() {
                                                _status = l
                                                    .anxCloudEnterCurrentPassword;
                                                _failed = true;
                                              });
                                              return;
                                            }
                                            _perform(() async {
                                              _recoveryCode = await _account
                                                  .rotateRecoveryCode(
                                                      currentPassword:
                                                          _password.text);
                                            }, l.anxCloudRecoveryRotated);
                                          },
                                    child: Text(l.anxCloudRotateRecovery)),
                                const SizedBox(height: 16),
                              ]))
                        ]),
                    const SizedBox(height: 8),
                    OutlinedButton(
                        onPressed: _busy
                            ? null
                            : () => _perform(() async {
                                  await _account.logoutAll();
                                  _recoveryCode = null;
                                  _usage = null;
                                }, l.anxCloudAllLoggedOut),
                        child: Text(l.anxCloudLogoutAll)),
                    const SizedBox(height: 8),
                    OutlinedButton(
                        onPressed: _busy
                            ? null
                            : () => _perform(() async {
                                  _recoveryCode = null;
                                  _usage = null;
                                  if (!await _account.logout()) {
                                    throw StateError('logout_local');
                                  }
                                }, l.anxCloudLoggedOut),
                        child: Text(l.cloudBaseReadingSyncLogout)),
                  ] else
                    Form(
                        key: _form,
                        child: Column(
                            crossAxisAlignment: CrossAxisAlignment.stretch,
                            children: [
                              Wrap(spacing: 8, runSpacing: 8, children: [
                                for (final mode in _AccountMode.values)
                                  ChoiceChip(
                                      label: Text(switch (mode) {
                                        _AccountMode.login =>
                                          l.cloudBaseReadingSyncLoginMode,
                                        _AccountMode.register =>
                                          l.cloudBaseReadingSyncRegisterMode,
                                        _AccountMode.recover =>
                                          l.anxCloudForgotPassword
                                      }),
                                      selected: _mode == mode,
                                      onSelected: _busy
                                          ? null
                                          : (_) => setState(() {
                                                _mode = mode;
                                                _status = null;
                                                _password.clear();
                                                _confirmation.clear();
                                                _recovery.clear();
                                              })),
                              ]),
                              const SizedBox(height: 16),
                              TextFormField(
                                  controller: _username,
                                  enabled: !_busy,
                                  autofillHints: const [AutofillHints.username],
                                  autocorrect: false,
                                  decoration: InputDecoration(
                                      labelText:
                                          l.cloudBaseReadingSyncUsername),
                                  validator: (value) =>
                                      RegExp(r'^[A-Za-z0-9][A-Za-z0-9._-]{1,47}$')
                                              .hasMatch(value?.trim() ?? '')
                                          ? null
                                          : l.anxCloudUsernameHelp),
                              if (recovering) ...[
                                const SizedBox(height: 16),
                                Text(l.anxCloudRecoverHelp),
                                TextFormField(
                                    controller: _recovery,
                                    enabled: !_busy,
                                    autocorrect: false,
                                    enableSuggestions: false,
                                    decoration: InputDecoration(
                                        labelText: l.anxCloudRecoveryCode),
                                    validator: (value) =>
                                        value?.trim().isNotEmpty == true
                                            ? null
                                            : l.anxCloudRecoverHelp),
                              ],
                              _passwordField(
                                  _password,
                                  recovering
                                      ? l.anxCloudNewPassword
                                      : l.selfHostedProgressSyncPassword,
                                  newPassword: registering || recovering,
                                  validator: (value) =>
                                      registering || recovering
                                          ? _validatePassword(value)
                                          : value?.isNotEmpty == true &&
                                                  value!.length <= 128
                                              ? null
                                              : l.anxCloudPasswordHelp),
                              if (registering || recovering)
                                _passwordField(_confirmation,
                                    l.cloudBaseReadingSyncConfirmPassword,
                                    newPassword: true,
                                    validator: (value) =>
                                        value == _password.text
                                            ? null
                                            : l.anxCloudPasswordMismatch),
                              const SizedBox(height: 24),
                              FilledButton(
                                  onPressed: _busy
                                      ? null
                                      : () {
                                          if (!_form.currentState!.validate()) {
                                            return;
                                          }
                                          _perform(() async {
                                            _recoveryCode = recovering
                                                ? await _account.recover(
                                                    endpoint:
                                                        _endpoint.text.trim(),
                                                    username: _username.text,
                                                    recoveryCode:
                                                        _recovery.text,
                                                    newPassword: _password.text)
                                                : await _account.authenticate(
                                                    endpoint:
                                                        _endpoint.text.trim(),
                                                    username: _username.text,
                                                    password: _password.text,
                                                    register: registering);
                                          }, l.anxCloudSignedIn);
                                        },
                                  child: Text(recovering
                                      ? l.anxCloudResetPassword
                                      : registering
                                          ? l.cloudBaseReadingSyncRegister
                                          : l.cloudBaseReadingSyncLogin)),
                              const SizedBox(height: 16),
                              ExpansionTile(
                                  tilePadding: EdgeInsets.zero,
                                  title: Text(l.anxCloudServerAddress),
                                  children: [
                                    TextFormField(
                                        controller: _endpoint,
                                        enabled: !_busy,
                                        autocorrect: false,
                                        keyboardType: TextInputType.url,
                                        decoration: InputDecoration(
                                            labelText: l
                                                .selfHostedProgressSyncEndpoint),
                                        validator: (value) {
                                          final uri =
                                              Uri.tryParse(value?.trim() ?? '');
                                          return uri != null &&
                                                  uri.scheme == 'https' &&
                                                  uri.host.isNotEmpty &&
                                                  uri.userInfo.isEmpty &&
                                                  !uri.hasQuery &&
                                                  !uri.hasFragment
                                              ? null
                                              : l.anxCloudHttpsRequired;
                                        }),
                                  ]),
                            ])),
                  const SizedBox(height: 8),
                  TextButton(
                      onPressed: _busy
                          ? null
                          : () => _perform(
                              () => _account.testConnection(
                                  endpoint:
                                      signedIn ? null : _endpoint.text.trim()),
                              l.commonSuccess),
                      child: Text(l.settingsSyncWebdavTestConnection)),
                  if (_busy)
                    Padding(
                        padding: const EdgeInsets.all(16),
                        child: Text(l.anxCloudWorking)),
                  if (_status != null)
                    Semantics(
                        liveRegion: true,
                        child: Padding(
                            padding: const EdgeInsets.symmetric(vertical: 16),
                            child: Text(_status!,
                                style: TextStyle(
                                    color: _failed
                                        ? Theme.of(context).colorScheme.error
                                        : null)))),
                  const SizedBox(height: 24),
                  Text(l.anxCloudIndependentAccounts,
                      style: Theme.of(context).textTheme.bodySmall),
                ]),
          )),
    );
  }
}
