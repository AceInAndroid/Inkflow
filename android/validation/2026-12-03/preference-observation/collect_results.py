from pathlib import Path
import re,json,sys
for name in sys.argv[1:]:
 p=Path(name);text=p.read_text();state={};cases={};failures={}
 for line in text.splitlines():
  if line.startswith('INSTRUMENTATION_STATUS: '):
   key,_,value=line[len('INSTRUMENTATION_STATUS: '):].partition('=');state[key]=value
  elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
   code=int(line.rsplit(' ',1)[1])
   if code!=1 and 'class' in state and 'test' in state:
    key=state.get('class','?')+'.'+state.get('test','?');cases[key]=code
    if code not in [0,-3,-4]:failures[key]=state.get('stack','')
   state={}
 result={'passed':sum(x==0 for x in cases.values()),'conditionalSkipped':sum(x in [-3,-4] for x in cases.values()),'failed':len(failures),'terminalCases':len(cases),'completed':'INSTRUMENTATION_CODE: -1' in text,'durationSeconds':float(re.findall(r'^Time: ([0-9.]+)',text,re.M)[-1]) if re.search(r'^Time: ([0-9.]+)',text,re.M) else None,'failures':failures,'cases':cases}
 p.with_suffix('.json').write_text(json.dumps(result,indent=2)+'\n')
 print(p.name,{k:v for k,v in result.items() if k not in ['cases','failures']},list(failures))
