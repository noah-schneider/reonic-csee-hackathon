#!/usr/bin/env python3
"""Audit the entire exported run, optionally pairing only the visits available in earlier runs."""
from argparse import ArgumentParser
from collections import Counter
import csv
import json
from pathlib import Path
import runpy
from statistics import mean, median
import subprocess
from tempfile import TemporaryDirectory

HERE = Path(__file__).resolve().parent
PROJECT = HERE.parents[1]
SUITE = PROJECT / 'test-suite'
study = runpy.run_path(str(HERE / 'summarize-study.py'))
read, save, additional = (study[k] for k in ('read', 'save', 'additional'))


def node(script, *args):
    return json.loads(subprocess.check_output(['node', HERE / script, *args]))


def rollup(folder, audit, photo, specs):
    totals = Counter()
    fields = Counter()
    types = {it['id']: it['type'] for block in read(PROJECT / 'datasets/checklist/checklist.example.en.json')['blocks']
             for segment in block['segments'] for it in segment['items']}
    rows = []
    for visit in audit['cases']:
        case = visit['id']
        extra, details = additional(case, folder, specs[case])
        report = read(folder / f'{case}.scored.json')
        converted = set(report['grade'].get('newlyAcceptedMeasurements', []))
        totals.update(extra)
        evidence = report.get('evidence') or {}
        totals.update(c['relation'] for c in evidence.get('comparisons', []))
        totals['claims'] += len(evidence.get('claims', []))
        totals['partialSelections'] += sum(' options. Disagreement confirmed:' in note
                                           for note in report['verification']['notes'])
        totals['newMeasurementMatches'] += len(converted)
        ids = [r['itemId'] for r in report['items'] if r['itemId'] in converted and r['statusMatches']]
        totals['newApplicableMatches'] += len(ids)
        for row in report['items']:
            typ = types[row['itemId']]
            if row['expectedStatus'] == 'filled':
                fields[typ] += 1
                fields[typ + 'Correct'] += int(row['statusMatches'] and row['valueMatches'])
            if row['expectedStatus'] == 'missing':
                fields['missingTo_' + row['actualStatus']] += 1
        t = visit['totals']
        rows.append(dict(case=case, keys=t['passedKeys'], total=t['keys'], expected=t['expectedConflicts'],
                         detected=t['detectedConflicts'], resolved=extra['supportedResolutions'],
                         falseFlags=t['falseConflicts'], ocr=extra['ocrHits'], targets=extra['ocrTargets'],
                         meter=extra['meterCorrect'], meterTotal=extra['meterFields'],
                         converted=len(ids), milliseconds=details['inferenceMillis']))
    t = audit['totals']
    if t['detectedConflicts'] + t['falseConflicts'] != t['twoSourceConflicts']:
        raise ValueError('One-sided conflict')
    return dict(cases=len(rows), totals=t, metrics=audit['summary'], photo=photo,
                additional=dict(totals), fields=dict(fields),
                medianSeconds=median(r['milliseconds'] for r in rows) / 1000, visits=rows)


def field_changes(old, new, baseline, candidate):
    """Keep regressions visible even when the net score improves. Never regrade a saved result."""
    changes = {}
    totals = Counter()
    fills = {}
    for key, left in baseline['perField'].items():
        right = candidate['perField'][key]
        if set(left['pass'] + left['fail']) != set(right['pass'] + right['fail']):
            raise ValueError(f'Applicable cases changed for {key}')
        row = dict(fixed=sorted(set(right['pass']) - set(left['pass'])),
                   lost=sorted(set(left['pass']) - set(right['pass'])),
                   newUnexpected=sorted(set(right['unexpected']) - set(left['unexpected'])),
                   clearedUnexpected=sorted(set(left['unexpected']) - set(right['unexpected'])))
        if not any(row.values()):
            continue
        # A visit-level semantic grader can change its verdict when other answers or flags change.
        # Count those flips in the published comparison, but do not claim a change in the answer.
        row['sameAnswer'] = []
        for case in row['fixed'] + row['lost']:
            if case not in fills:
                fills[case] = [read(folder / f'{case}.filled.json')['items'] for folder in (old, new)]
            a, b = (items.get(key) for items in fills[case])
            if a == b:
                row['sameAnswer'].append(case)
        changes[key] = row
        totals.update({name: len(cases) for name, cases in row.items()})
    return dict(totals=dict(totals), fields=changes)


def visit_changes(baseline, candidate):
    """Weight each visit equally and show losses hidden by changes on longer checklists."""
    def counts(visit, metric):
        if metric == 'keys':
            return visit['totals']['passedKeys'], visit['totals']['keys']
        row = visit['stats'].get(metric, {})
        return row.get('matched', 0), row.get('total', 0)

    left, right = ({case['id']: case for case in audit['cases']} for audit in (baseline, candidate))
    if left.keys() != right.keys():
        raise ValueError('Paired visit sets differ')
    result = {}
    for metric in ('substantive', 'choices', 'Freetext', 'Image', 'missing', 'keys'):
        before, after, gained, lost = [], [], [], []
        for case in sorted(left):
            old, n = counts(left[case], metric)
            new, total = counts(right[case], metric)
            if n != total:
                raise ValueError(f'Changed {metric} denominator for {case}')
            if not n:
                continue
            before.append(old / n)
            after.append(new / n)
            if new > old:
                gained.append(case)
            elif new < old:
                lost.append(case)
        if before:
            result[metric] = dict(before=mean(before), after=mean(after), gained=gained, lost=lost,
                                  unchanged=len(before) - len(gained) - len(lost), visits=len(before))
    return result


def pair(before, run, specs):
    """Use only the intersection of saved exports. Never count the same visit twice."""
    with TemporaryDirectory() as temp:
        old, new = (Path(temp) / phase for phase in ('before', 'after'))
        old.mkdir()
        new.mkdir()
        for source in before:
            for file in source.glob('case-*.scored.json'):
                if not (run / file.name).exists():
                    continue
                case = file.name.split('.')[0]
                if (old / file.name).exists():
                    raise ValueError(f'Overlapping baselines for {case}')
                for suffix in ('filled', 'scored'):
                    name = f'{case}.{suffix}.json'
                    (old / name).symlink_to((source / name).resolve())
                    (new / name).symlink_to((run / name).resolve())
        photo = node('compare-photos.mjs', old, new)
        baseline, candidate = (node('audit-eval.mjs', folder) for folder in (old, new))
        return dict(before=rollup(old, baseline, photo['before'], specs),
                    after=rollup(new, candidate, photo['after'], specs),
                    fieldChanges=field_changes(old, new, baseline, candidate),
                    visitChanges=visit_changes(baseline, candidate),
                    pairedChanges=photo['pairedChanges'])


def consumption(run, ids, log_folder, allow_partial):
    logs = study['usage'](log_folder or run.parent, run.name)
    if not logs:
        if log_folder:
            raise ValueError('No completed visits in worker logs')
        return None
    if set(logs) - set(ids) or (not allow_partial and set(logs) != set(ids)):
        raise ValueError('Worker logs and exports do not match')
    stages = {}
    for calls in logs.values():
        for call in calls:
            stats = stages.setdefault(call['stage'], Counter())
            stats['calls'] += 1
            stats['live'] += int(call['attempts'] > 0)
            stats['retries'] += max(0, call['attempts'] - 1)
            stats['estimatedUSD'] += call['usd']
            for field in ('input', 'cached', 'output'):
                stats[field] += call[field]
    return dict(completeVisits=len(logs), missingVisits=sorted(set(ids) - set(logs)), stages=stages)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('run', type=Path)
    parser.add_argument('--before', type=Path, nargs='+')
    parser.add_argument('--logs', type=Path, help='Directory with original or recovered per-worker logs')
    parser.add_argument('--allow-partial-usage', action='store_true',
                        help='Report token usage only for complete logs. All scored outputs are still required.')
    args = parser.parse_args()
    ids = {x['id'] for x in read(SUITE / 'manifest.json')['cases']}
    if {p.name.split('.')[0] for p in args.run.glob('case-*.scored.json')} != ids:
        parser.error('Expected all manifest cases, exactly once')
    specs = {v['id']: v for v in read(SUITE / 'specs.json')}
    audit = node('audit-eval.mjs', args.run)
    photos = node('compare-photos.mjs', args.run, args.run)
    save(args.run / 'summary.json', audit)
    save(args.run / 'photos.json', photos['visits'])
    result = rollup(args.run, audit, photos['after'], specs)
    result['usage'] = consumption(args.run, ids, args.logs, args.allow_partial_usage)
    save(args.run / 'results.json', result)
    with (args.run / 'visits.csv').open('w', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=result['visits'][0])
        writer.writeheader()
        writer.writerows(result['visits'])
    if args.before:
        save(args.run / 'paired.json', pair(args.before, args.run, specs))
    print(json.dumps(result['totals'], indent=2))


if __name__ == '__main__':
    main()
