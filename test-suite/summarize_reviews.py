#!/usr/bin/env python3
"""Join blinded source decisions to saved fills. No network calls. Never replace the strict reference scores."""
import argparse
from collections import Counter
import csv
import json
from pathlib import Path

from adjudicate import read, selected, validate


def shared_sources(answer, decision, sources):
    """Match the underlying file or speaker segment, never a keyword from the reader's explanation."""
    photos = {sources['photos'][idx] for idx in decision['photos']}
    segments = {idx for idx in decision['statements'] if idx < sources['segments']}
    extra = {'extra/' + sources['documents'][idx - sources['segments']] for idx in decision['statements']
             if idx >= sources['segments']}
    refs = answer.get('evidence') or []
    visual = any(ref.get('type') == 'photo' and ref.get('file') in photos for ref in refs)
    text = any(ref.get('type') == 'transcript' and
               (ref.get('file') in extra or ref.get('segment') in segments) for ref in refs)
    return (visual and text) if decision['status'] == 'active_conflict' else (visual or text)


def classify(answer, actual, decision, sources):
    """Only credit an explicit, source-cited deferral when the blind reader independently found a reason."""
    if actual not in ('needs_human', 'conflict'):
        return 'not_deferred'
    if answer.get('value') not in (None, '', {}, []):
        return 'value_present'
    if not decision['usable'] or not answer.get('evidence'):
        return 'unverified'
    if decision['answerable']:
        return 'answer_available'
    if decision['status'] == 'active_conflict':
        if actual != 'conflict':
            return 'missed_conflict'
        return 'justified' if shared_sources(answer, decision, sources) else 'unverified'
    if decision['status'] in ('undecided', 'insufficient') and actual == 'needs_human':
        return 'justified' if shared_sources(answer, decision, sources) else 'unverified'
    return 'unverified'


def review_case(run, folder, case):
    report = read(run / f'{case}.scored.json')
    fill = read(run / f'{case}.filled.json')['items']
    audit = read(folder / f'{case}.json')
    items = {it['itemId']: it for it in report['items']}
    if report['caseId'] != case or audit['case'] != case or report['error'] or not report['verification']['valid']:
        raise ValueError(f'Cannot review {case}')
    keys = selected(report['items'])
    if list(audit['decisions']) != keys:
        raise ValueError(f'Incomplete review of {case}')
    checked = validate(list(audit['decisions'].values()), keys, audit['sources'])
    if checked != audit['decisions']:
        raise ValueError('Mismatched question mapping')
    for key in keys:
        item, decision = items[key], checked[key]
        actual, expected = item['actualStatus'], item['expectedStatus']
        answer = fill.get(key, {})
        label = decision['status'] if decision['usable'] else 'unverified'
        yield dict(case=case, itemId=key, title=item['title'], expected=expected, actual=actual,
                   valueMatches=item['valueMatches'], independent=label, answerable=decision['answerable'],
                   abstention=classify(answer, actual, decision, audit['sources']))


def summarize(rows):
    def group(group_rows, field='independent'):
        return dict(Counter(r[field] for r in group_rows))
    reference = [r for r in rows if r['expected'] == 'conflict']
    detected = [r for r in rows if r['actual'] == 'conflict']
    extra = [r for r in detected if r['expected'] != 'conflict']
    deferred = [r for r in rows if r['abstention'] not in ('not_deferred', 'value_present')]
    return dict(reviewed=len(rows), referenceConflicts=group(reference), detectedConflicts=group(detected),
                referenceMisses=group(r for r in reference if r['actual'] != 'conflict'),
                extraConflicts=group(extra),
                emptyDeferrals=group(deferred, 'abstention'),
                unexpectedFills=group(r for r in rows if r['actual'] == 'filled' and r['expected'] == 'missing'),
                correctedWithMatchingValue=sum(r['independent'] == 'corrected' and r['valueMatches']
                                               and r['actual'] == 'filled' for r in reference))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('run', type=Path)
    parser.add_argument('independent', type=Path)
    args = parser.parse_args()
    ids = sorted(p.name.split('.')[0] for p in args.run.glob('case-*.scored.json'))
    if not ids:
        parser.error('No scored visits')
    rows = [r for case in ids for r in review_case(args.run, args.independent, case)]
    result = dict(visits=len(ids), **summarize(rows))
    (args.independent / 'summary.json').write_text(json.dumps(result, indent=2) + '\n')
    with (args.independent / 'review.csv').open('w', newline='') as stream:
        if rows:
            writer = csv.DictWriter(stream, fieldnames=rows[0])
            writer.writeheader()
            writer.writerows(rows)
    print(json.dumps(result, indent=2))


if __name__ == '__main__':
    main()
