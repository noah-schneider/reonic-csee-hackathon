"""Generate an evidence review list from a saved Docker run, without model calls."""
from pathlib import Path
import json
import sys

from metrics import SUITE, additional, read


def review(folder, cases, photos):
    specs = {s['id']: s for s in read(SUITE / 'specs.json')}
    for case, photo in zip(cases, photos, strict=True):
        visit = case['id']
        assert photo['id'] == visit
        extra, details = additional(visit, folder, specs[visit])
        result = read(folder / (visit + '.scored.json'))
        reference = read(SUITE / 'cases' / visit / 'expected.json')
        high = [i for i, flag in enumerate(reference.get('flags', [])) if flag['level'] == 'high']
        uncovered = [i for i in high if i not in result['grade']['coveredReferences']]
        # These fields need source review. No mismatch is automatically an unsafe answer.
        mismatches = [i for i in result['items'] if not (i['statusMatches'] and i['valueMatches'])]
        filled = [i['itemId'] for i in mismatches if i['actualStatus'] == 'filled']
        disputes = [c['key'] for c in details['conflicts'] if not c['resolved']]
        agreements = [i['itemId'] for i in result['items'] if i['actualStatus'] == 'filled' and i not in mismatches]
        confirmed = [p for p in photo['photos'] if p['after'] == 'filled']
        quality = photo['quality']
        # Repeated trade checks with the same option count once per visit.
        def disputed(expected):
            return len({label for q in quality for label in (q['after'] or []) if q['expected'][label] == expected})
        yield dict(id=visit, matched=case['stats'].get('substantive', {}).get('matched', 0),
                   applicable=case['stats'].get('substantive', {}).get('total', 0),
                   flagsHigh=len(high), uncovered=uncovered, filled=filled, disputes=disputes,
                   extraFills=sum(i['expectedStatus'] == 'missing' and i['actualStatus'] == 'filled' for i in mismatches),
                   abstentions=sum(i['actualStatus'] == 'needs_human' for i in mismatches),
                   expected=case['totals']['expectedConflicts'], detected=case['totals']['detectedConflicts'],
                   resolved=extra['supportedResolutions'], extraFlags=case['totals']['falseConflicts'],
                   ocr=extra['ocrHits'], targets=extra['ocrTargets'], confirmed=len(confirmed),
                   extraPhotos=sum(p['expected'] != 'filled' for p in confirmed),
                   falsePass=disputed(False), falseAlarm=disputed(True),
                   sample=agreements[0] if agreements else None, elapsedMs=result['inferenceMillis'])


if __name__ == '__main__':
    print(json.dumps(list(review(Path(sys.argv[1]), **json.load(sys.stdin))), indent=2))
