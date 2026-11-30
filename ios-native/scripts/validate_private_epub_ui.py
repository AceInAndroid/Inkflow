#!/usr/bin/env python3
"""Private, source-only simulator UI/relaunch validation. No production hooks.

Requires existing Xcode/iOS simulators, Ruby xcodeproj, and locked ZIPFoundation
checkouts. Never install over com.inkflow.native. All private artifacts stay in a
new mode-0700 temporary directory and the uniquely identified validation app.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import plistlib
import shutil
import subprocess
import tempfile
import uuid

ROOT = Path(__file__).resolve().parents[1]
EXPECTED = 'db667ee3625a0a78667fefa0d5435d4bfec520b1182fae37ce166226166e7f76'


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def command(args, log=None, check=True, timeout=600):
    if log:
        with log.open('w') as stream:
            result = subprocess.run([str(a) for a in args], stdout=stream, stderr=subprocess.STDOUT,
                                    text=True, timeout=timeout)
    else:
        result = subprocess.run([str(a) for a in args], capture_output=True, text=True, timeout=timeout)
    if check and result.returncode:
        # Never echo XCTest output: failure diagnostics can contain private UI.
        raise RuntimeError(f'{args[0]} failed ({result.returncode}); inspect private evidence at {log}')
    return result


def sim(*args, **kwargs):
    return command(['xcrun', 'simctl', *args], **kwargs)


def protected_data(device):
    result = sim('get_app_container', device, 'com.inkflow.native', 'data', check=False)
    if result.returncode:
        return {'installed': False}
    container = Path(result.stdout.strip())
    # Keep only a digest of user documents/preferences, never contents or names.
    digest = hashlib.sha256()
    count = 0
    for folder in ('Documents', 'Library/Preferences'):
        for path in sorted((container / folder).rglob('*')):
            if path.is_file():
                digest.update(str(path.relative_to(container)).encode())
                digest.update(path.read_bytes())
                count += 1
    return {'installed': True, 'files': count, 'sha256': digest.hexdigest()}


def run():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--device', action='append', required=True, help='Existing simulator UDID; repeat for sequential devices')
    parser.add_argument('--epub', type=Path, help='Defaults to unique Downloads EPUB with the authorized prefix and size')
    parser.add_argument('--packages', type=Path, default=Path.home() / 'Library/Caches/InkflowValidation/SourcePackages')
    parser.add_argument('--output', type=Path, help='New private evidence directory (must not exist)')
    args = parser.parse_args()
    os.umask(0o077)
    if args.epub:
        source = args.epub.expanduser().resolve()
    else:
        matches = [p for p in (Path.home() / 'Downloads').glob('纳瓦尔宝典*.epub') if p.stat().st_size == 651242]
        if len(matches) != 1:
            raise RuntimeError('Expected exactly one authorized Downloads prefix/size match')
        source = matches[0]
    if source.stat().st_size != 651242 or sha(source) != EXPECTED:
        raise RuntimeError('Authorized private input size/digest mismatch')
    devices = json.loads(sim('list', 'devices', 'available', '-j').stdout)['devices']
    available = {d['udid']: d for group in devices.values() for d in group}
    if any(device not in available for device in args.device):
        raise RuntimeError('Requested existing simulator is unavailable')
    if args.output:
        output = args.output.resolve()
        output.mkdir(mode=0o700, parents=False, exist_ok=False)
    else:
        output = Path(tempfile.mkdtemp(prefix='inkflow-private-ui-'))
    print(f'Private evidence directory: {output}', flush=True)
    project = output / 'project'
    project.mkdir()
    for name in ('InkflowNative', 'InkflowNative.xcodeproj', 'ThirdParty'):
        shutil.copytree(ROOT / name, project / name)
    for name in ('SeedTests.swift', 'UITests.swift'):
        shutil.copy2(ROOT / 'scripts/private_epub_ui' / name, project / name)
    shutil.copy2(ROOT / 'InkflowNativeTests/TextPageLayoutTests.swift', project / 'TextPageLayoutTests.swift')
    source_hashes = {p.name: sha(p) for p in (ROOT / 'InkflowNative').glob('*.swift')}
    bundle_id = f'com.inkflow.native.validation.{uuid.uuid4().hex}'
    command(['ruby', ROOT / 'scripts/private_epub_ui/make_project.rb', project, bundle_id])
    derived = output / 'derived'
    common = ['xcodebuild', '-project', project / 'InkflowNative.xcodeproj', '-scheme', 'PrivateEPUB',
              '-configuration', 'Debug', '-derivedDataPath', derived, '-clonedSourcePackagesDirPath', args.packages,
              '-disableAutomaticPackageResolution', '-onlyUsePackageVersionsFromResolvedFile',
              'ARCHS=arm64', 'CODE_SIGNING_ALLOWED=NO']
    command([*common, '-destination', 'generic/platform=iOS Simulator', 'build-for-testing'], output / 'build.log')
    original_run = next((derived / 'Build/Products').glob('*.xctestrun'))
    results = []
    for device in dict.fromkeys(args.device):
        evidence = output / device
        evidence.mkdir()
        was_shutdown = available[device]['state'] == 'Shutdown'
        try:
            if was_shutdown:
                sim('boot', device, log=evidence / 'boot.log')
            sim('bootstatus', device, '-b', log=evidence / 'bootstatus.log')
            before = protected_data(device)
            (evidence / 'user-data-before.json').write_text(json.dumps(before, sort_keys=True) + '\n')
            sim('install', device, derived / 'Build/Products/Debug-iphonesimulator/InkflowNative.app')
            container = Path(sim('get_app_container', device, bundle_id, 'data').stdout.strip())
            documents = container / 'Documents'
            documents.mkdir(exist_ok=True)
            documents.chmod(0o700)
            if (documents / 'NativeLibrary').exists():
                raise RuntimeError('Fresh isolated application unexpectedly has an existing library')
            shutil.copy2(source, documents / 'validation-input.epub')
            test_run = plistlib.loads(original_run.read_bytes())
            for name, config in test_run.items():
                if isinstance(config, dict) and 'TestBundlePath' in config:
                    config.setdefault('EnvironmentVariables', {}).update({
                        'INKFLOW_VALIDATION_DOCUMENTS': str(documents), 'INKFLOW_VALIDATION_BUNDLE_ID': bundle_id})
            run_file = derived / 'Build/Products' / f'{device}.xctestrun'
            run_file.write_bytes(plistlib.dumps(test_run))
            stage_counts = {}
            for target in ('InkflowNativeTests/TextPageLayoutTests',
                           'InkflowNativeTests/PrivateEPUBSeedTests/testImportAndRenderedSource',
                           'PrivateEPUBUITests/PrivateEPUBUITests/testRenderedNavigationAndProcessRelaunch'):
                stage = 'renderer' if target.endswith('/TextPageLayoutTests') else 'seed' if target.startswith('InkflowNativeTests') else 'ui'
                result_bundle = evidence / f'{stage}.xcresult'
                print(f'{device}: running {stage} rendered validation', flush=True)
                command(['xcodebuild', 'test-without-building', '-xctestrun', run_file,
                         '-destination', f'platform=iOS Simulator,id={device}', '-parallel-testing-enabled', 'NO',
                         '-disable-concurrent-destination-testing', '-test-timeouts-enabled', 'YES',
                         '-default-test-execution-time-allowance', '90',
                         '-maximum-test-execution-time-allowance', '120', '-only-testing:' + target,
                         '-resultBundlePath', result_bundle], evidence / f'{stage}.log')
                summary = json.loads(command(['xcrun', 'xcresulttool', 'get', 'test-results', 'summary', '--path', result_bundle]).stdout)
                passed = summary.get('passedTests', 0)
                expected = sum(1 for line in (project / 'TextPageLayoutTests.swift').read_text().splitlines()
                               if line.strip().startswith('func test')) if stage == 'renderer' else 1
                if passed != expected or summary.get('failedTests') != 0 or summary.get('skippedTests', 0) != 0:
                    raise RuntimeError(f'{stage} must execute exactly {expected} passing tests without skips')
                stage_counts[stage] = passed
            container = Path(sim('get_app_container', device, bundle_id, 'data').stdout.strip())
            documents = container / 'Documents'
            ui = json.loads((documents / 'validation-ui-summary.json').read_text())
            oracle = json.loads((documents / 'private-oracle.json').read_text())
            for name in ('private-render.png', 'private-ui-initial.png', 'private-ui-before-relaunch.png', 'private-ui-after-relaunch.png'):
                shutil.copy2(documents / name, evidence / name)
            after = protected_data(device)
            (evidence / 'user-data-after.json').write_text(json.dumps(after, sort_keys=True) + '\n')
            if before != after:
                raise RuntimeError('Existing user application documents/preferences changed')
            results.append({'device': device, 'bundleID': bundle_id, 'sourceOnly': True,
                            'importPath': 'isolated simulator Documents input -> production LibraryStore.importFilesAsync',
                            'systemFileImporter': False, 'testsPassed': sum(stage_counts.values()), 'stageTestsPassed': stage_counts, 'userDataPreserved': before == after,
                            **{k: oracle[k] for k in ('chapterCount', 'illustrationCount', 'renderedAttachments', 'renderedRangeStart', 'renderedRangeLength', 'renderedWidth', 'renderedHeight', 'screenshotImageMeanAbsoluteError', 'blankImageMeanAbsoluteError', 'screenshotImageMatchesSource')},
                            **ui})
        finally:
            sim('terminate', device, bundle_id, check=False, log=evidence / 'terminate.log')
            if was_shutdown:
                sim('shutdown', device, check=False, log=evidence / 'shutdown.log')
    if source.stat().st_size != 651242 or sha(source) != EXPECTED:
        raise RuntimeError('Private source changed during validation')
    if source_hashes != {p.name: sha(p) for p in (ROOT / 'InkflowNative').glob('*.swift')}:
        raise RuntimeError('Production sources changed during validation; results describe the copied snapshot only')
    summary = {'schema': 1, 'sourceSHA256': source_hashes, 'privateInputBytes': 651242, 'privateInputSHA256': EXPECTED,
               'devices': results, 'productionHooksAdded': False, 'modelCallsRequested': False,
               'physicalHardware': False, 'publisherLayoutFidelity': False}
    (output / 'summary.json').write_text(json.dumps(summary, indent=2, sort_keys=True) + '\n')
    print(f'Verified private scalar summary: {output / "summary.json"}', flush=True)


if __name__ == '__main__':
    run()
