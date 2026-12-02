from pathlib import Path
import tempfile, shutil, subprocess, os, json, plistlib
source=Path('/Users/bingzhang/Documents/code/anx-reader/ios-native/scripts/validate_external_txt.sh')
results=[]
for case in ['success','build-failure','first-conflict','second-conflict','two-devices','missing-provider']:
 with tempfile.TemporaryDirectory(prefix='inkflow-external-probe-') as temp:
  root=Path(temp);scripts=root/'scripts';(scripts/'private_epub_ui').mkdir(parents=True)
  shutil.copy2(source,scripts/source.name)
  for name in ['ExternalDocumentTests.swift','SeedTests.swift','make_project.rb']:(scripts/'private_epub_ui'/name).touch()
  for name in ['InkflowNative','InkflowNative.xcodeproj','ThirdParty','InkflowNativeTests']:(root/name).mkdir()
  (root/'InkflowNative'/'Info.plist').write_bytes(plistlib.dumps({}))
  (root/'InkflowNativeTests'/'TextPageLayoutTests.swift').touch()
  tools=root/'tools';tools.mkdir();calls=root/'calls.jsonl'
  stubs={'ruby':'#!/bin/sh\nexit 0\n','xcrun':'''#!/usr/bin/env python3
import os,sys
print('group.com.apple.FileProvider.LocalStorage\\t'+os.environ['PROBE_ROOT']+'/providers/'+sys.argv[3])
''','xcodebuild':'''#!/usr/bin/env python3
import os,sys,json
with open(os.environ['PROBE_CALLS'],'a') as out:out.write(json.dumps(sys.argv[1:])+'\\n')
sys.exit(7 if os.environ.get('PROBE_BUILD_FAIL')=='1' else 0)
'''}
  for name,body in stubs.items():p=tools/name;p.write_text(body);p.chmod(0o755)
  devices=['one','two'] if case=='two-devices' else ['one']
  providers=[]
  for device in devices:
   p=root/'providers'/device/'File Provider Storage';p.mkdir(parents=True);providers.append(p)
  if case=='missing-provider':providers[0].rmdir()
  conflict=None
  if case in ['first-conflict','second-conflict']:
   conflict=providers[0]/('InkflowExternalPages.txt' if case=='first-conflict' else 'InkflowExternalSecond.txt');conflict.write_bytes(b'preexisting-owned-by-someone-else')
  env=dict(os.environ,PATH=str(tools)+os.pathsep+os.environ['PATH'],PROBE_ROOT=str(root),PROBE_CALLS=str(calls),PROBE_BUILD_FAIL='1' if case=='build-failure' else '0')
  proc=subprocess.run(['bash',str(scripts/source.name),*devices],env=env,capture_output=True,text=True)
  actual=[json.loads(line) for line in calls.read_text().splitlines()] if calls.exists() else []
  expected=0 if case in ['success','two-devices'] else None
  assert (proc.returncode==0)==(expected==0),(case,proc.returncode,proc.stderr)
  if conflict:assert conflict.read_bytes()==b'preexisting-owned-by-someone-else'
  owned=[p for folder in providers if folder.is_dir() for p in folder.iterdir() if p!=conflict]
  assert not owned,(case,owned)
  assert len(actual)==({'success':1,'build-failure':1,'two-devices':2}.get(case,0)),(case,actual)
  if case=='two-devices':assert [a[0] for a in actual]==['test','test-without-building']
  results.append({'case':case,'passed':True,'exitCode':proc.returncode,'mockBuildCalls':len(actual),'preexistingBytesPreserved':bool(conflict),'ownedProviderFilesRemaining':0})
print(json.dumps({'scope':'Command-stub script control flow only; not simulator or UI passes','source':str(source),'cases':results},indent=2))
