#!/usr/bin/env python3
"""Validates the generated site-visit cases. Stdlib only. Exit code 1 if anything fails.

  python validate.py                 check everything
  python validate.py --snapshot      record the fingerprint of the held-out golden set (metadata only)
"""
import hashlib, json, os, re, sys
from datetime import date
from pathlib import Path

ROOT = Path(__file__).resolve().parent
REPO = ROOT.parent
CHECKLIST_PATH = REPO / 'datasets/checklist/checklist.example.en.json'
GOLDEN_DIRS = [REPO / 'datasets/photos', REPO / 'datasets/transcripts']
FINGERPRINT = ROOT / 'golden.fingerprint'
FILLABLE = ('Radio', 'Checkbox', 'Image', 'Freetext')
STATUSES = ('filled', 'missing', 'conflict', 'needs_human', 'not_applicable')

# Words that tell a model the input is not a real visit. Whole words only, so "latest" or "demolish" pass.
BANNED = re.compile(
    r"\b(fiction\w*|fictitious|synthetic\w*|tests?|tested|testing|test ?cases?|mock\w*|simulat\w+|hypothetical\w*"
    r"|dumm(?:y|ies)|placeholder\w*|fake\w*|scenario\w*|eval\w*|benchmark\w*|demos?|john doe|jane doe|acme)\b"
    r"|example\.com|123456789", re.I)
# Only names a phone, drone or messenger would produce; anything descriptive is a spoiler.
CAMERA_NAME = re.compile(
    r"^(IMG_\d{4}|DJI_\d{4}|PXL_\d{8}_\d{9}|\d{8}_\d{6}|WhatsApp_Image_\d{4}-\d\d-\d\d_at_\d\d\.\d\d\.\d\d)\.jpe?g$")


def banned_hits(text):
    return sorted({m.group(0).lower() for m in BANNED.finditer(text)})


def golden_fingerprint():
    """Hash of names, sizes and mtimes of the held-out files. Never opens a file and never prints a name."""
    rows = []
    for d in GOLDEN_DIRS:
        for base, _, files in os.walk(d):
            for f in files:
                st = os.stat(os.path.join(base, f))
                rows.append(f"{os.path.relpath(os.path.join(base, f), REPO)}|{st.st_size}|{st.st_mtime_ns}")
    return {'sha256': hashlib.sha256('\n'.join(sorted(rows)).encode()).hexdigest(), 'files': len(rows)}


def snapshot_golden():
    if not FINGERPRINT.exists():
        FINGERPRINT.write_text(json.dumps(golden_fingerprint(), indent=1) + '\n')


def checklist_items():
    c = json.loads(CHECKLIST_PATH.read_text())
    return {it['id']: it for b in c['blocks'] for s in b['segments'] for it in s['items']}


def is_image(path):
    b = path.read_bytes()
    jpeg = b[:3] == b'\xff\xd8\xff' and b[-2:] == b'\xff\xd9'
    png = b[:8] == b'\x89PNG\r\n\x1a\n'
    return (jpeg or png) and len(b) > 20_000


def check_case(d, items, err, spec):
    cid = d.name
    e = lambda msg: err(f'{cid}: {msg}')
    tp, photos_dir = d / 'input/transcript.json', d / 'input/photos'
    for p in (tp, photos_dir, d / 'expected.json', d / 'meta.json'):
        if not p.exists():
            return e(f'missing {p.relative_to(d)}')

    # transcript schema
    tr = json.loads(tp.read_text())
    segs = tr.get('segments')
    if set(tr) != {'meetingName', 'segments'} or not isinstance(tr.get('meetingName'), str) or not tr['meetingName'].strip():
        e('transcript must have exactly "meetingName" and "segments"')
    if not isinstance(segs, list) or len(segs) < 30:
        return e('transcript needs at least 30 segments')
    last = -1.0
    for i, s in enumerate(segs):
        if set(s) != {'timeSeconds', 'speaker', 'text'}:
            e(f'segment {i}: keys must be timeSeconds, speaker, text')
        elif not (isinstance(s['timeSeconds'], (int, float)) and s['timeSeconds'] > last):
            e(f'segment {i}: timeSeconds not strictly increasing')
        elif not re.fullmatch(r'Speaker \d', s['speaker']) or not isinstance(s['text'], str) or not s['text'].strip():
            e(f'segment {i}: bad speaker or empty text')
        else:
            last = s['timeSeconds']

    # photos
    photos = sorted(p.name for p in photos_dir.iterdir())
    if not photos:
        e('no photos')
    for name in photos:
        if not CAMERA_NAME.match(name):
            e(f'photo name "{name}" does not look like a camera file')
        if not is_image(photos_dir / name):
            e(f'photo "{name}" is not a valid JPEG/PNG')

    # realism lint over everything the pipeline sees
    for p in sorted((d / 'input').rglob('*')):
        rel = str(p.relative_to(d / 'input'))
        hits = banned_hits(re.sub(r'[\W_\d]+', ' ', rel))
        if p.is_file() and p.suffix in ('.json', '.txt', '.md', '.eml'):
            hits += banned_hits(p.read_text())
        if hits:
            e(f'banned words in input/{rel}: {hits}')

    # expected.json against the checklist
    exp = json.loads((d / 'expected.json').read_text())
    fill = exp.get('items', {})
    fillable = {i for i, it in items.items() if it['type'] in FILLABLE}
    if set(fill) != fillable:
        e(f'expected.json items differ from the fillable checklist items: missing {len(fillable - set(fill))}, unknown {len(set(fill) - fillable)}')
    for iid, f in fill.items():
        it = items.get(iid)
        if not it or it['type'] not in FILLABLE:
            continue
        w = lambda msg: e(f'"{it["title"][:40]}": {msg}')
        if f.get('status') not in STATUSES:
            w(f'status {f.get("status")!r}')
        v = f.get('value')
        part_ids = {p['id'] for p in it.get('parts', [])}
        if f.get('status') == 'filled' and v is None:
            w('filled without a value')
        if v is not None:
            if it['type'] == 'Radio' and v not in part_ids:
                w(f'value {v!r} is not a part id')
            if it['type'] == 'Checkbox' and not (isinstance(v, list) and set(v) <= part_ids):
                w('value must be a list of part ids')
            if it['type'] == 'Freetext' and not (isinstance(v, str) and v.strip()):
                w('value must be non-empty text')
            if it['type'] == 'Image':
                if not isinstance(v, dict) or not set(v) <= part_ids:
                    w('value must map part ids to file names')
                else:
                    for pid, files in v.items():
                        part = next(p for p in it['parts'] if p['id'] == pid)
                        if not files or len(files) > part['maxAttachments'] or not set(files) <= set(photos):
                            w(f'slot {part["title"]!r}: empty, too many, or unknown files')
        for ev in f.get('evidence', []):
            if ev.get('type') == 'photo':
                if ev.get('file') not in photos:
                    w(f'evidence photo {ev.get("file")!r} does not exist')
            elif ev.get('type') == 'transcript' and 'file' in ev:  # quote from an extra source
                src = d / 'input' / ev['file']
                if not src.is_file() or ev.get('quote', '\0') not in src.read_text():
                    w(f'quote not found in {ev["file"]}')
            elif ev.get('type') == 'transcript':
                i = ev.get('segment')
                if not (isinstance(i, int) and 0 <= i < len(segs)) or not ev.get('quote') or ev['quote'] not in segs[i]['text']:
                    w(f'transcript quote does not match segment {i}')
            else:
                w(f'evidence type {ev.get("type")!r}')
    for fl in exp.get('flags', []):
        if fl.get('level') not in ('high', 'medium', 'low') or not fl.get('text'):
            e('bad flag')

    # meta
    meta = json.loads((d / 'meta.json').read_text())
    appointment = meta.get('appointment') or {}
    start, end = (appointment.get(key, '') for key in ('start', 'end'))
    if not all(re.fullmatch(r'(?:[01]\d|2[0-3]):[0-5]\d', str(t)) for t in (start, end)) or start >= end:
        e('appointment needs an increasing local HH:MM time range')
    elif spec and not start <= spec['start'] < end:
        e('recording starts outside the appointment')
    if not re.fullmatch(r'.+ \d+\w*, \d{5} .+', appointment.get('address') or ''):
        e('appointment needs a street, house number, postcode and town')
    try:
        date.fromisoformat(meta.get('visit_date', ''))
    except (ValueError, TypeError):
        e('invalid visit date')
    if set(meta.get('photos', {})) != set(photos):
        e('meta.json photos do not match input/photos')
    if spec:
        if appointment != spec.get('appointment') or meta.get('visit_date') != spec['date']:
            e('appointment or visit date differs from specs.json')
        by_key = {info['key']: info for info in meta['photos'].values()}
        if set(by_key) != {p['k'] for p in spec['photos']}:
            e('photo keys differ from specs.json')
        for p in spec['photos']:
            qa = by_key.get(p['k'], {}).get('qa') or {}
            if p.get('show') and not qa.get('ok'):
                e(f'missing or failed photo check for {p["k"]}')
            for token in p.get('read', []):
                if token not in qa.get('observed', '').replace(' ', ''):
                    e(f'photo check could not read {token} in {p["k"]}')
    blocked = set(meta.get('key_assertions', {}).get('must_stay_unassigned', []))
    for iid, f in fill.items():
        if items.get(iid, {}).get('type') == 'Image' and isinstance(f.get('value'), dict):
            for files in f['value'].values():
                if isinstance(files, list) and blocked.intersection(files):
                    e('a photo marked as unassigned appears in an expected slot')
    for k in ('category', 'edge_cases', 'key_assertions'):
        if not meta.get(k):
            e(f'meta.json lacks {k}')
    if meta.get('generation', {}).get('open_issues'):
        e(f'unresolved generation issues: {meta["generation"]["open_issues"]}')
    return len(segs), len(photos)


def main():
    if '--snapshot' in sys.argv:
        return snapshot_golden()
    errors = []
    items = checklist_items()
    dirs = sorted(p for p in (ROOT / 'cases').iterdir() if p.is_dir()) if (ROOT / 'cases').exists() else []
    definitions = json.loads((ROOT / 'specs.json').read_text())
    specs = {s['id']: s for s in definitions}
    if not specs or len(specs) != len(definitions) or list(specs) != [d.name for d in dirs]:
        errors.append('specs.json must list each case directory exactly once, in order')
    seg_total = photo_total = 0
    for d in dirs:
        before = len(errors)
        r = check_case(d, items, errors.append, specs.get(d.name))
        if r:
            seg_total, photo_total = seg_total + r[0], photo_total + r[1]
        print(f'{"ok  " if len(errors) == before else "FAIL"} {d.name}' + (f'  {r[0]} segments, {r[1]} photos' if r else ''))

    manifest = json.loads((ROOT / 'manifest.json').read_text()) if (ROOT / 'manifest.json').exists() else {}
    if [c['id'] for c in manifest.get('cases', [])] != [d.name for d in dirs]:
        errors.append('manifest.json does not list exactly the case directories')
    for case in manifest.get('cases', []):
        spec = specs.get(case['id'], {})
        if case.get('appointment') != spec.get('appointment') or case.get('visit_date') != spec.get('date'):
            errors.append(case['id'] + ': manifest schedule differs from specs.json')
    if manifest.get('totals') != {'cases': len(dirs), 'photos': photo_total, 'segments': seg_total}:
        errors.append('manifest.json totals differ from the visit inputs')

    if not FINGERPRINT.exists():
        errors.append('golden.fingerprint missing (run validate.py --snapshot before generating)')
    elif json.loads(FINGERPRINT.read_text()) != golden_fingerprint():
        errors.append('datasets/photos or datasets/transcripts changed since the snapshot')
    else:
        print('ok   golden set untouched (datasets/photos, datasets/transcripts)')

    print(f'\n{len(dirs)} cases, {seg_total} transcript segments, {photo_total} photos')
    for m in errors:
        print('ERROR', m)
    print('PASS' if not errors else f'FAIL: {len(errors)} error(s)')
    sys.exit(1 if errors else 0)


if __name__ == '__main__':
    main()
