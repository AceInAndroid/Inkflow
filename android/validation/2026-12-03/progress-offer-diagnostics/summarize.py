"""Summarize raw default AndroidJUnitRunner output; adb exit 0 is not a test pass."""
import json
import re
import sys
from pathlib import Path


def summarize(path):
    text = Path(path).read_text()
    block, cases, failures, expected = {}, {}, {}, None
    for line in text.splitlines():
        if line.startswith('INSTRUMENTATION_STATUS: '):
            key, _, value = line[len('INSTRUMENTATION_STATUS: '):].partition('=')
            block[key] = value
            if key == 'numtests':
                expected = int(value)
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            code = int(line.rsplit(': ', 1)[1])
            if code <= 0 and 'class' in block and 'test' in block:
                name = block['class'] + '.' + block['test']
                cases[name] = code
                if code in (-1, -2):
                    failures[name] = block.get('stack', block.get('stream', 'Failure without stack'))
            block = {}
    duration = re.findall(r'^Time: ([0-9.]+)$', text, re.M)
    return dict(passed=sum(c == 0 for c in cases.values()),
                conditionalSkipped=sum(c in (-3, -4) for c in cases.values()),
                failed=sum(c in (-1, -2) for c in cases.values()),
                terminalCases=len(cases), expectedCases=expected,
                completed=expected == len(cases) and ('OK (' in text or 'FAILURES!!!' in text),
                durationSeconds=float(duration[-1]) if duration else None,
                failures=failures, cases=cases)


if __name__ == '__main__':
    for path in sys.argv[1:]:
        result = summarize(path)
        Path(path).with_suffix('.json').write_text(json.dumps(result, indent=2) + '\n')
        print(Path(path).name, {k: v for k, v in result.items() if k not in ('cases', 'failures')})
