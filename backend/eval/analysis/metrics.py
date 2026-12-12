"""Shared saved-run checks and cost accounting. No provider calls."""
from pathlib import Path
import json
import os
import re
import subprocess
import sys

EVAL = Path(__file__).resolve().parents[1]
PROJECT = EVAL.parents[1]
SUITE = PROJECT / 'test-suite'
sys.path.insert(0, str(SUITE))
from readings import matches

# Standard short-context USD per million tokens, 2026-12-12. Model pages linked in model-study.md.
RATES = {
    'gpt-6.3-astra': (8, .40, 40), 'gpt-6.2-astra': (8, .40, 40),
    'gpt-6.2-sol': (2, .10, 10), 'gpt-6.1-terra': (1, .05, 5),
    'gpt-6-luna': (.10, .01, .50), 'gpt-5.5': (5, .50, 30)
}


def read(path):
    return json.loads(path.read_text())


def save(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n')


def node(command, *args):
    executable = os.environ.get('EVAL_NODE', 'node')
    return json.loads(subprocess.check_output([executable, EVAL / 'cli.mjs', command, *args]))


def usage(root, name):
    """The CLI prints a case line after its workers have joined and its grading call finished."""
    cases = {}
    for path in sorted(root.glob(name + '-*.log')):
        if not re.fullmatch(re.escape(name) + r'-\d+\.log', path.name):
            continue
        calls = []
        for line in path.read_text().splitlines():
            if ' AI_USAGE ' in line:
                c = dict(field.split('=', 1) for field in line.split(' AI_USAGE ')[1].split())
                for k in ('ms', 'attempts', 'input', 'cached', 'output'):
                    c[k] = int(c[k])
                assert 0 <= c['cached'] <= c['input'] <= 272_000 and c['output'] >= 0
                price, cached, completion = RATES[c['model']]
                c['usd'] = ((c['input'] - c['cached']) * price + c['cached'] * cached + c['output'] * completion) / 1e6
                if c['stage'] == 'checklist_grading':
                    assert (c['model'], c['effort']) == ('gpt-5.5', 'medium')
                calls.append(c)
            elif re.match(r'^case-\d+ \S+ trace=', line):
                case = line.split()[0]
                assert case not in cases and calls, (case, path)
                cases[case] = calls
                calls = []
    return cases


def additional(case, folder, spec):
    files = SUITE / 'cases' / case
    meta = read(files / 'meta.json')
    expected = read(files / 'expected.json')['items']
    actual = read(folder / (case + '.filled.json'))['items']
    report = read(folder / (case + '.scored.json'))
    targets = {p['k']: p.get('read', []) for p in spec['photos']}
    ocr = []
    for file, photo in meta['photos'].items():
        readings = [r['value'] for r in report['ocrReadings'].get(file, []) if r['legible']]
        for target in targets[photo['key']]:
            ocr.append(dict(file=file, target=target, hit=bool(matches(target, readings))))
    meter = []
    conflicts = []
    for item in report['items']:
        key = item['itemId']
        want = expected[key]
        got = actual.get(key, {})
        if item['title'] == 'Meter number' and want.get('value'):
            meter.append(str(got.get('value', '')).strip().upper() == want['value'].strip().upper())
        if 'conflict' not in (item['expectedStatus'], item['actualStatus']):
            continue
        sources = {c['type'] for c in got.get('evidence', [])}
        flagged = item['actualStatus'] == 'conflict'
        if flagged:
            assert {'photo', 'transcript'} <= sources, (case, key, 'one-sided conflict')
        conflicts.append(dict(title=item['title'], key=key, expected=item['expectedStatus'] == 'conflict',
                              flagged=flagged, hasValue=got.get('value') is not None,
                              resolved=flagged and item['statusMatches'] and item['valueMatches']
                              and got.get('value') is not None))
    counts = dict(ocrHits=sum(t['hit'] for t in ocr), ocrTargets=len(ocr),
                  meterCorrect=sum(meter), meterFields=len(meter), meterVisits=int(bool(meter)),
                  meterVisitsCorrect=int(bool(meter) and all(meter)),
                  supportedResolutions=sum(c['resolved'] for c in conflicts),
                  wrongResolutions=sum(c['flagged'] and c['hasValue'] and not c['resolved'] for c in conflicts))
    return counts, dict(ocr=ocr, conflicts=conflicts, meter=meter, inferenceMillis=report['inferenceMillis'])
