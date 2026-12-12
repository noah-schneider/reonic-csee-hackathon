"""Offline, paired scoring for the targeted December holdout. Never infer labels from omissions."""
from collections import Counter
import hashlib
import json
from pathlib import Path
import random
import shutil
from statistics import mean
import sys
from tempfile import TemporaryDirectory

from metrics import SUITE, node, read

HOLDOUT = SUITE / 'holdout'
SEAL = '158d2a1e377d3bfa9dcad4ba348aafd0e8a4e2bae5c87678c05abd0ba23cc476'
VIEW_SEAL = '94b06cbaa4c3bb174f6093d6659869816ddd1d6f231eaefd76e6407da00a4fe5'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def verify(folder, seal_hash, actual):
    seal = folder / 'SHA256SUMS'
    if digest(seal) != seal_hash:
        raise ValueError('Holdout checksum list changed')
    files = {path: sha for sha, path in (line.split('  ', 1) for line in seal.read_text().splitlines())}
    if actual != set(files):
        raise ValueError('Holdout file set changed')
    for path, sha in files.items():
        if digest(folder / path) != sha:
            raise ValueError(f'Changed holdout file {path}')


def references():
    actual = {str(f.relative_to(HOLDOUT)) for f in (HOLDOUT / 'cases').rglob('*') if f.is_file()}
    verify(HOLDOUT, SEAL, actual | {'PROTOCOL.md', 'manifest.json'})
    labels = {}
    for case in read(HOLDOUT / 'manifest.json')['cases']:
        folder = HOLDOUT / 'cases' / case['id']
        keys = read(folder / 'meta.json')['key_assertions']['items']
        expected = read(folder / 'expected.json')['items']
        if len(keys) != len(expected) or expected != {
            k['item_id']: dict(status=k['status'], value=k['value']) for k in keys
        }:
            raise ValueError(f'Inconsistent targets for {case["id"]}')
        labels[case['id']] = case, keys
    return labels


def prepare_views(destination):
    """Keep the original filenames, transcripts, documents and labels byte-for-byte."""
    views = HOLDOUT / 'views'
    photos = {p.stem: p for p in views.glob('case-*.jpg')}
    verify(views, VIEW_SEAL, {'PROTOCOL.md'} | {p.name for p in photos.values()})
    labels = {k: v for k, v in references().items() if k in photos}
    if set(labels) != set(photos):
        raise ValueError('Unknown visit in matched views')
    destination.mkdir(parents=True, exist_ok=False)
    for visit, photo in photos.items():
        case = destination / 'cases' / visit
        shutil.copytree(HOLDOUT / 'cases' / visit, case)
        original, = (case / 'input/photos').glob('*.jpg')
        shutil.copyfile(photo, original)
    (destination / 'manifest.json').write_text(json.dumps(dict(cases=[v[0] for v in labels.values()])))
    return labels


def outcomes(folder, labels, suite=HOLDOUT):
    for suffix in ('filled', 'scored'):
        if {f.name.split('.')[0] for f in folder.glob(f'case-*.{suffix}.json')} != set(labels):
            raise ValueError(f'{folder} does not contain the complete holdout')
    # Reuse the normal quote, photo, condition and fill audit before reading the item scores.
    audit = node('audit', folder, suite)
    result = {}
    for visit, (_, keys) in labels.items():
        report = read(folder / f'{visit}.scored.json')
        if any(report['grade'].values()):
            raise ValueError('Expected deterministic grading only')
        scores = {row['itemId']: row for row in report['items']}
        if set(scores) != {key['item_id'] for key in keys}:
            raise ValueError(f'Changed scored fields on {visit}')
        for field, score in scores.items():
            result[visit, field] = dict(status=score['actualStatus'], value=score['valueMatches'],
                                        passed=score['statusMatches'] and score['valueMatches'])
    if audit['totals']['passedKeys'] != sum(r['passed'] for r in result.values()):
        raise ValueError('Item and key scores disagree')
    if audit['totals']['twoSourceConflicts'] != audit['totals']['detectedConflicts'] + audit['totals']['falseConflicts']:
        raise ValueError('Conflict without both sources')
    return result, audit['totals']


def summary(rows):
    before = sum(r['before']['passed'] for r in rows)
    after = sum(r['after']['passed'] for r in rows)
    gains = sum(r['after']['passed'] and not r['before']['passed'] for r in rows)
    return dict(checks=len(rows), before=before, after=after, gains=gains, losses=before + gains - after,
                statuses={side: Counter(r[side]['status'] for r in rows) for side in ['before', 'after']})


def devices(rows):
    """Count a common serial once per form and also once per household."""
    selected = [r for r in rows if r['field'] in ('meter_no', 'hotwater')]
    visits = {r['visit'] for r in selected}
    complete = {side: sum(all(r[side]['passed'] for r in selected if r['visit'] == v) for v in visits)
                for side in ('before', 'after')}
    return dict(all=summary(selected), completeVisits=dict(total=len(visits), **complete),
                meters=summary([r for r in selected if r['field'] == 'meter_no']),
                water=summary([r for r in selected if r['field'] == 'hotwater']),
                disputed=summary([r for r in selected if r['expected'] == 'conflict']),
                consistent=summary([r for r in selected if r['expected'] == 'filled']))


def paired(visits):
    # Draw visits, not individual fields. Repeated registration copies share evidence.
    rng = random.Random(20261212)
    diff = []
    for _ in range(10_000):
        sample = rng.choices(visits, k=len(visits))
        diff.append(100 * sum(v['after'] - v['before'] for v in sample) / sum(v['checks'] for v in sample))
    diff.sort()
    means = {side: mean(v[side] / v['checks'] for v in visits) for side in ['before', 'after']}
    return dict(equalVisitMean=means, pooledChange95pp=[diff[249], diff[9749]],
                improved=sum(v['after'] > v['before'] for v in visits),
                declined=sum(v['after'] < v['before'] for v in visits))


def compare(before, after, views=False):
    with TemporaryDirectory() as temp:
        suite = Path(temp) / 'visits' if views else HOLDOUT
        labels = prepare_views(suite) if views else references()
        a, left = outcomes(before, labels, suite)
        b, right = outcomes(after, labels, suite)
    rows = []
    for visit, (case, keys) in labels.items():
        for key in keys:
            k = visit, key['item_id']
            rows.append(dict(visit=visit, language=case['language'], mode=case['registration'],
                             group=key['group'], trade=key['trade'], field=key['field'],
                             expected=key['status'], before=a[k], after=b[k]))
    visits = {v: summary([r for r in rows if r['visit'] == v]) for v in labels}
    groups = {g: summary([r for r in rows if r['group'] == g]) for g in sorted({r['group'] for r in rows})}
    return dict(seal=VIEW_SEAL if views else SEAL, sources=dict(before=left, after=right), all=summary(rows),
                applicable=summary([r for r in rows if r['expected'] != 'missing']),
                byStatus={s: summary([r for r in rows if r['expected'] == s])
                          for s in sorted({r['expected'] for r in rows})},
                devices=devices(rows), groups=groups, visits=visits, paired=paired(list(visits.values())), rows=rows)


if __name__ == '__main__':
    if sys.argv[1] == '--prepare-views':
        prepare_views(Path(sys.argv[2]))
    else:
        print(json.dumps(compare(Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3:] == ['--views']), indent=2))
