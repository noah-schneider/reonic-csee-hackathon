#!/usr/bin/env python3
"""Pool audited visit counts, raw readings and measured API use. No network calls."""
import csv
import json
import re
import subprocess
import sys
from collections import Counter
from hashlib import sha256
from pathlib import Path
from statistics import median

SCRIPTS = Path(__file__).resolve().parent
PROJECT = SCRIPTS.parents[1]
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


def run(script, *args):
    return json.loads(subprocess.check_output(['node', SCRIPTS / script, *args]))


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


def aggregate(root, protocol, variant, specs, reference_calls):
    folder = root / variant
    assert {p.name.split('.')[0] for p in folder.glob('case-*.scored.json')} == set(protocol['cases'])
    audit = run('audit-eval.mjs', folder)
    comparison = run('compare-photos.mjs', root / 'control', folder)
    save(folder / 'summary.json', audit)
    save(folder / 'comparison.json', comparison)
    raw = usage(root, variant)
    assert set(raw) == set(protocol['cases'])
    stats = Counter()
    details = {}
    stage_costs = Counter()
    for case in protocol['cases']:
        counts, info = additional(case, folder, specs[case])
        stats.update(counts)
        details[case] = dict(info, counts=counts, usage=raw[case])
        for c in raw[case]:
            stage = c['stage']
            grade = stage == 'checklist_grading'
            live = c['attempts'] > 0
            stats['retries'] += max(0, c['attempts'] - 1)
            if live:
                reference_calls.setdefault(c['key'], c)
            if grade:
                stats['gradingUSD'] += c['usd']
                continue
            stats['calls'] += 1
            stats['live'] += int(live)
            stats['spentUSD'] += c['usd']
            # For a paired warm call, use only its exact control request, never zero-cost extrapolation.
            estimate = c if live else reference_calls[c['key']]
            stats['standardUSD'] += estimate['usd']
            for key in ('input', 'cached', 'output'):
                stats[key] += estimate[key]
            stage_costs[stage] += estimate['usd']
    t = audit['totals']
    assert t['twoSourceConflicts'] == t['detectedConflicts'] + t['falseConflicts']
    n = len(details)
    visits = {v['id']: v for v in comparison['visits']}
    for row in audit['cases']:
        entry = details[row['id']]
        entry['totals'] = row['totals']
        entry['summary'] = row['stats']
        pairs = visits[row['id']]['photos']
        entry['photoCounts'] = dict(found=sum(bool(p['expected'] and p['after']) for p in pairs),
                                    targets=sum(bool(p['expected']) for p in pairs),
                                    extras=sum(bool(p['after'] and not p['expected']) for p in pairs))
    save(folder / 'measurements.json', details)
    return dict(cases=n, totals=t, metrics=audit['summary'], photo=comparison['after'], extra=dict(stats),
                meanUSD=stats['standardUSD'] / n, stageUSD=dict(stage_costs),
                medianSeconds=median(v['inferenceMillis'] for v in details.values()) / 1000)


def breakdown(root, results):
    # Keep whole visits paired even when both registration blocks contain the same meter.
    groups = {'earlier': {5, 9, 29, 37}, 'regular': {41, 43, 44}, 'compressed': {46, 47, 50},
              'well-framed': {53, 54}}
    data = {n: read(root / n / 'measurements.json') for n in results}
    rows = []
    for name, entries in data.items():
        counts = {}
        for case, entry in entries.items():
            t = entry['totals']
            p = entry['photoCounts']
            x = entry['counts']
            d = t['passedKeys'] - data['control'][case]['totals']['passedKeys']
            counts[case] = dict(visits=1, keyPass=t['passedKeys'], keyTotal=t['keys'],
                                deltaKeys=d, won=int(d > 0), lost=int(d < 0),
                                expected=t['expectedConflicts'], detected=t['detectedConflicts'],
                                resolved=x['supportedResolutions'], extra=t['falseConflicts'],
                                falseAlarmVisits=int(t['falseConflicts'] > 0),
                                visitsWithDisputes=int(t['expectedConflicts'] > 0),
                                visitsDisputeDetected=int(t['detectedConflicts'] > 0),
                                placed=p['found'], photoTargets=p['targets'], extraPhotos=p['extras'],
                                ocrHits=x['ocrHits'], ocrTargets=x['ocrTargets'],
                                meterVisitsCorrect=x['meterVisitsCorrect'], meterVisits=x['meterVisits'])
        for group, ids in {**groups, 'all': set.union(*groups.values())}.items():
            subset = [v for k, v in counts.items() if int(k.split('-')[1]) in ids]
            assert len(subset) == len(ids)
            summed = {k: sum(v[k] for v in subset) for k in subset[0]}
            omitted = [(summed['deltaKeys'] - v['deltaKeys']) / (summed['keyTotal'] - v['keyTotal'])
                       for v in subset]
            rows.append(dict(variant=name, group=group, **summed,
                             minOmitOne=min(omitted), maxOmitOne=max(omitted)))
    with (root / 'cohorts.csv').open('w', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=rows[0])
        writer.writeheader()
        writer.writerows(rows)


def main():
    root = Path(sys.argv[1]).resolve()
    protocol = read(root / 'protocol.json')
    for file, digest in protocol['hashes'].items():
        assert sha256((PROJECT / file).read_bytes()).hexdigest() == digest, file
    specs = {s['id']: s for s in read(SUITE / 'specs.json')}
    results, calls = {}, {}
    variants = dict(protocol['variants'])
    if (root / 'follow-up.json').exists():
        variants.update(read(root / 'follow-up.json'))
    if (root / 'missing-observations.yaml').exists():
        variants.update({'masked-control': None, 'masked-direct': None})
    for variant in variants:
        results[variant] = aggregate(root, protocol, variant, specs, calls)
    control = usage(root, 'control')
    for variant in ('direct', 'review-sol', 'review-astra', 'masked-control', 'masked-direct'):
        if variant not in variants:
            continue
        requests = usage(root, variant)
        paired = {}
        for case in protocol['cases']:
            def upstream(calls):
                return sorted(c['key'] for c in calls if c['stage'].startswith(('block_synthesis_', 'photo_triage',
                              'photo_detail_ocr', 'text_claim_extraction', 'claim_reconciliation', 'project_scope')))
            paired[case] = upstream(control[case]) == upstream(requests[case])
        results[variant]['matchedUpstreamKeys'] = paired
    breakdown(root, results)
    save(root / 'results.json', results)
    with (root / 'results.csv').open('w', newline='') as stream:
        writer = None
        for variant, data in results.items():
            row = dict(variant=variant, **data['totals'], **data['extra'],
                       **{f'photo_{k}': v for k, v in data['photo'].items() if not isinstance(v, dict)},
                       medianSeconds=data['medianSeconds'], meanUSD=data['meanUSD'])
            if writer is None:
                writer = csv.DictWriter(stream, fieldnames=row)
                writer.writeheader()
            writer.writerow(row)


if __name__ == '__main__':
    main()
