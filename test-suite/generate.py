#!/usr/bin/env python3
"""Generates the site-visit cases defined in specs.json: transcript, photos, expected.json, meta.json, manifest.json.

  python generate.py                      everything that is not on disk yet (safe to re-run)
  python generate.py --cases case-01,case-07
  python generate.py --redo-transcripts   rewrite transcripts (photos are kept)
  python generate.py --redo-photos        regenerate photos (transcripts are kept)

Needs OPENAPI_PLATFORM_KEY in ../.env and Pillow. Never reads datasets/photos or datasets/transcripts.
"""
import argparse, base64, io, json, os, random, re, sys, threading, time, urllib.error, urllib.request
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta
from pathlib import Path

from PIL import Image, ImageChops, ImageEnhance

from validate import CHECKLIST_PATH, FILLABLE, banned_hits, snapshot_golden

ROOT = Path(__file__).resolve().parent
TEXT_MODEL = os.getenv('FIXTURE_WRITER_MODEL', 'gpt-6.2-sol')
IMAGE_MODEL = 'gpt-image-2.6-sunburst'
AUDIT_MODEL = os.getenv('FIXTURE_AUDIT_MODEL', 'gpt-5.4')


def check_auditor(model, creators=()):
    def family(name):
        return re.sub(r'-\d{4}-\d{2}-\d{2}$', '', name.strip().casefold())

    used = (TEXT_MODEL, IMAGE_MODEL, *creators, os.getenv('EVAL_GRADER_MODEL', 'gpt-5.5'),
            os.getenv('OPENAI_TEXT_MODEL', 'gpt-6.2-sol'), os.getenv('OPENAI_VISION_MODEL', 'gpt-6.2-astra'),
            os.getenv('OPENAI_OCR_MODEL', 'gpt-6.2-astra'), os.getenv('OPENAI_CONFLICT_MODEL', ''))
    if not model.strip() or family(model) in {family(name) for name in used}:
        raise ValueError('Choose an independent fixture auditor')


check_auditor(AUDIT_MODEL)
CHECKLIST = json.loads(CHECKLIST_PATH.read_text())
ITEMS = [(bi, it) for bi, b in enumerate(CHECKLIST['blocks']) for s in b['segments'] for it in s['items']]
LOCK = threading.Lock()

# Spec key -> item id prefix(es). Keys with two ids fill the PV and the heat pump registration block alike.
KEYS = {
    'size': '6c27d96c', 'ems': 'b5e75f13', 'timeline': '9e6950c6', 'competitor': 'b9ff8b42', 'wishes': '3a610b58',
    'listed': 'e38f2040', 'ownership': 'f2e029d6', 'scaffold': 'bd6aa2b7', 'building_info': 'c492d8da',
    'pitch': 'faf31360', 'tile': 'd9a11fbf', 'cab_replace': '9e18fc3f', 'cab_no': 'adf45a2f',
    'hotwater': 'b4da743f', 'solarthermal': '1de0a7b5', 'hw_info': 'aeea755f', 'passage': '4de79312',
    'boiler_notes': 'f2efc498', 'distance': 'a2aa5384', 'outdoor_info': 'ba7ef50f',
    'dob': '04111cdb 6e3005da', 'p14a': '5b22bc4f 493519fa', 'ctrl': 'f44ea8c2 562091a5',
    'existing_pv': '0c08e347', 'existing_details': 'f730f804', 'meter_no': '02312763 8d990f28',
    'meter_loc': '28e68255 56a5c6e3', 'merged_nos': '4e92c68d', 'property': '95a7efc3', 'merge': 'bbb6898c',
    'meter_change': 'c72e7218', 'apply_meter': '3f99f655', 'quality': '148134d0 025b3032',
}
# Photo slot key -> image part id prefix(es).
SLOTS = {
    'scaffold_ph': '806a352f', 'roof_cover': '842e9534', 'roof_nocover': 'c917b002', 'tile_ph': 'a21f5534',
    'cab_ph': 'fc1b7bf0', 'st_ph': '755742a1', 'heating_ph': 'a154952f', 'nameplate_ph': '02baa8c8',
    'indoor_ph': '30ec4aa4', 'wall_in_ph': '7f133743', 'outdoor_ph': '1d850399', 'wall_out_ph': '401c890e',
    'm180': '99f5a523 c2cc9f8f', 'm280': 'c7fb337b', 'hak_ph': 'd9ccf6b2', 'poa': 'e5d8e8bc 90b82921',
}
# For filled answers, photos in these slots are added as evidence automatically.
RELATED = {'tile': 'tile_ph', 'cab_replace': 'cab_ph', 'scaffold': 'scaffold_ph', 'hotwater': 'heating_ph',
           'solarthermal': 'st_ph', 'distance': 'outdoor_ph', 'meter_no': 'm180'}
# Image slots that do not apply when the thing to photograph does not exist.
NA_IF_NO = {'st_ph': 'solarthermal', 'm280': 'existing_pv'}
# Slots whose photos must be read (numbers, nameplates, forms, fuses, tile profile): generated at high quality.
HIGH_SLOTS = {'m180', 'm280', 'nameplate_ph', 'poa', 'hak_ph', 'cab_ph', 'tile_ph'}
SEGMENTS = [100, 140]  # transcript length; a spec overrides it with "segments": [lo, hi]

ITEM_KEY = {it['id']: k for k, v in KEYS.items() for p in v.split() for _, it in ITEMS if it['id'].startswith(p)}
PART_SLOT = {pt['id']: k for k, v in SLOTS.items() for p in v.split() for _, it in ITEMS for pt in it.get('parts', []) if pt['id'].startswith(p)}
assert len(ITEM_KEY) == sum(len(v.split()) for v in KEYS.values()) and len(PART_SLOT) == sum(len(v.split()) for v in SLOTS.values())
TITLE = {k: next(it['title'] for _, it in ITEMS if ITEM_KEY.get(it['id']) == k) for k in KEYS}


# ---------- OpenAI ----------

def api(path, body, timeout=600):
    key = os.getenv('OPENAI_API_KEY') or os.getenv('OPENAPI_PLATFORM_KEY')
    if not key:
        key = next(line.split('=', 1)[1].strip().strip('"\'') for line in (ROOT.parent / '.env').read_text().splitlines()
                   if line.startswith(('OPENAPI_PLATFORM_KEY=', 'OPENAI_API_KEY=')))
    err = None
    for attempt in range(6):
        try:
            req = urllib.request.Request('https://api.openai.com/v1/' + path, json.dumps(body).encode(),
                                         {'Authorization': 'Bearer ' + key, 'Content-Type': 'application/json'})
            with urllib.request.urlopen(req, timeout=timeout) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            err = f'HTTP {e.code}: {e.read().decode(errors="replace")[:400]}'
            if e.code not in (408, 409, 429, 500, 502, 503, 504):
                raise RuntimeError(err)
        except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
            err = repr(e)
        time.sleep(min(60, 3 * 2 ** attempt) + random.random())
    raise RuntimeError(err)


def chat_json(model, content, schema, effort):
    r = api('chat/completions', {
        'model': model, 'messages': content, 'reasoning_effort': effort,
        'response_format': {'type': 'json_schema', 'json_schema': {'name': 'out', 'strict': True, 'schema': schema}}})
    return json.loads(r['choices'][0]['message']['content'])


def obj(**props):
    return {'type': 'object', 'properties': props, 'required': list(props), 'additionalProperties': False}


STR, INT = {'type': 'string'}, {'type': 'integer'}
arr = lambda x: {'type': 'array', 'items': x}


# ---------- spec helpers ----------

def norm(f):
    if f is None:
        return {'s': 'missing'}
    if f == 'n/a':
        return {'s': 'not_applicable'}
    return f if isinstance(f, dict) else {'v': f}


def in_scope(spec, block_index):
    return spec['scope'] == 'both' or (spec['scope'] == 'pv') == (block_index in (0, 2))


def scope_keys(spec):
    return [k for k in KEYS if any(in_scope(spec, bi) for bi, it in ITEMS if ITEM_KEY.get(it['id']) == k)]


def value_text(v):
    return 'all four points are fine' if v == 'all' else ', '.join(v) if isinstance(v, list) else str(v)


def spoken(spec):
    """key -> what the conversation establishes. Everything else in scope must stay open in the transcript."""
    out = {}
    for k in scope_keys(spec):
        f = norm(spec['facts'].get(k))
        if k != 'quality' and f.get('tr', True) and ('v' in f or 'say' in f):
            out[k] = f.get('say') or value_text(f['v'])
    return out


def left_open(spec):
    said = spoken(spec)
    return [k for k in scope_keys(spec) if k not in said and k != 'quality' and norm(spec['facts'].get(k)).get('s') != 'not_applicable']


def photo_names(spec):
    """Deterministic file names that look like they came off a phone, a drone or a messenger."""
    rng = random.Random(spec['id'])
    t = datetime.fromisoformat(f"{spec['date']}T{spec['start']}") + timedelta(minutes=rng.randint(6, 15))
    n, dji, names = rng.randint(1200, 9200), rng.randint(20, 900), {}
    for p in spec['photos']:
        dup = p.get('post', '').startswith('dup:')
        t += timedelta(seconds=1 if dup else rng.randint(25, 240))
        cam = p.get('cam', spec['camera'])
        if cam == 'DJI':
            dji += 1
            name = f'DJI_{dji:04d}'
        elif cam == 'IMG':
            n += 1 if dup else rng.randint(1, 2)
            name = f'IMG_{n:04d}'
        elif cam == 'PXL':
            name = f'PXL_{t:%Y%m%d_%H%M%S}{rng.randint(0, 999):03d}'
        elif cam == 'WA':
            name = f'WhatsApp_Image_{t:%Y-%m-%d}_at_{t:%H.%M.%S}'
        else:
            name = f'{t:%Y%m%d_%H%M%S}'
        names[p['k']] = name + '.jpg'
    assert len(set(names.values())) == len(names)
    return names


def case_dir(spec):
    return ROOT / 'cases' / spec['id']


def load_state(spec):
    p = case_dir(spec) / '.state.json'
    return json.loads(p.read_text()) if p.exists() else {'photos': {}}


def save_state(spec, state):
    (case_dir(spec) / '.state.json').write_text(json.dumps(state, indent=1, ensure_ascii=False))


# ---------- transcript ----------

WRITER = """You write verbatim speech-to-text transcripts of on-site customer appointments of German installers of photovoltaic systems and heat pumps. The appointment takes place in Germany; the conversation is in English. German place names, product names and the odd German technical term may appear naturally.

The result must read exactly like an automatic transcript of a real, unscripted recording:
- {lo} to {hi} segments. Lengths vary a lot: many one-word backchannels and half sentences, and a few longer turns of three or four sentences.
- Small talk, filler words, false starts, self-corrections, interruptions, people talking past each other. The visit has the pacing of a real walkthrough as far as "brief" allows: arriving and talking in the kitchen or hallway, then down to the cellar or boiler room, the meter cabinet, then outside for the roof and garden, and a wrap-up at the door. Moving between rooms produces its own talk (mind your head, the light switch is on the left, sorry about the mess).
- Several short digressions that have nothing to do with the form: electricity and gas prices and tariffs, what was renovated in the house over the years and by whom, the weather, how long craftsmen and the grid operator take these days, family, parking, coffee, the garden. Digressions must not settle or hint at any "leave_open" topic.
- Nobody reads out a form and nobody sums up like a form. Information comes up the way it does in real conversations, spread over the whole visit, sometimes prompted by a question, sometimes volunteered. Homeowners talk like laypeople in everyday, colloquial wording ("there's just the one meter down there, always has been") and the consultant reacts like a person, never with tidy record lines such as "No merging of meters noted" or "So that is a no on the competing offer".
- Speaker labels are "Speaker 1", "Speaker 2", ... numbered in the order in which people first speak.
- Plain spoken text only: no stage directions, no brackets, no markdown, no speaker names inside the label.
- Write meter numbers, model names, dates of birth and measurements exactly as given.
- Never use these words in any form: fictional, fictitious, synthetic, test, tested, testing, mock, simulated, simulation, hypothetical, dummy, placeholder, fake, scenario, evaluate, evaluation, benchmark, demo, example.

Content rules:
- Every entry in "establish" must come out clearly in the conversation, with that content and nothing contradicting it. If an entry describes a change of mind, the earlier position comes first and the final decision clearly later.
- Topics in "leave_open" must stay open: nobody answers them, guesses at them, or implies an answer. It is fine if they are simply never raised.
- The consultant mentions taking photos now and then but never describes or assesses what the photos show, unless an "establish" entry says so.
- Do not introduce further technical facts about the roof, the electrical installation, the meters or the heating beyond "brief" and "establish"; digressions stay on harmless ground.

Return the segments, who each speaker is, and for every "establish" key one piece of evidence: the 0-based index of the segment that settles it and a quote of 4 to 25 words copied character for character from that segment's text (for a change of mind: the final decision)."""

TR_SCHEMA = obj(segments=arr(obj(speaker=STR, text=STR)), speakers=arr(obj(speaker=STR, person=STR)),
                evidence=arr(obj(key=STR, segment=INT, quote=STR)))

VERIFIER = """You audit a transcript of an installer's site visit against a list of checks. Report only clear problems.
- kind "stated": the transcript must support "expected" (wording may differ; for a change of mind the final position counts). Problem if it is absent, contradicted, or left contradictory.
- kind "open": the transcript must NOT give a usable answer to this checklist question. Problem if someone clearly answers it.
Return an empty list if everything holds."""

VERIFY_SCHEMA = obj(issues=arr(obj(key=STR, problem=STR)))


def check_transcript(spec, out):
    """Deterministic checks; fixes evidence that points at the wrong segment. Returns (evidence, problems)."""
    segs, need, problems, ev = out['segments'], spoken(spec), [], {}
    speakers = {f'Speaker {i + 1}' for i in range(len(spec['speakers']))}
    lo, hi = spec.get('segments', SEGMENTS)
    if not lo - 5 <= len(segs) <= hi + 15:
        problems.append(f'{len(segs)} segments, need {lo} to {hi}')
    if {s['speaker'] for s in segs} != speakers or any(not s['text'].strip() for s in segs):
        problems.append(f'speaker labels must be exactly {sorted(speakers)} and every segment needs text')
    hits = banned_hits(' '.join(s['text'] for s in segs))
    if hits:
        problems.append(f'forbidden words used: {hits}')
    for e in out['evidence']:
        q = e['quote'].strip()
        idx = [e['segment']] if 0 <= e['segment'] < len(segs) and q in segs[e['segment']]['text'] else [i for i, s in enumerate(segs) if q in s['text']]
        if e['key'] in need and q and idx:
            ev[e['key']] = {'segment': idx[0], 'quote': q}
    for k in need:
        if k not in ev:
            problems.append(f'evidence quote for "{k}" is missing or not a verbatim part of a segment')
    return ev, problems


def audit_transcript(spec, segments, model=AUDIT_MODEL):
    need, keep_open = spoken(spec), left_open(spec)
    checks = json.dumps([{'key': k, 'kind': 'stated', 'question': TITLE[k], 'expected': v} for k, v in need.items()]
                        + [{'key': k, 'kind': 'open', 'question': TITLE[k]} for k in keep_open], ensure_ascii=False)
    numbered = '\n'.join(f'[{i}] {s["speaker"]}: {s["text"]}' for i, s in enumerate(segments))
    return chat_json(model, [{'role': 'system', 'content': VERIFIER}, {'role': 'user', 'content': f'CHECKS\n{checks}\n\nTRANSCRIPT\n{numbered}'}], VERIFY_SCHEMA, 'medium')['issues']


def make_transcript(spec, redo):
    d = case_dir(spec)
    state = load_state(spec)
    lo, hi = spec.get('segments', SEGMENTS)
    done = state.get('transcript', {})
    # resumable: a transcript written for another length target or left with open issues is rewritten
    if (d / 'input/transcript.json').exists() and done.get('target', [55, 95]) == [lo, hi] and not done.get('open_issues') and not redo:
        return
    writer = WRITER.replace('{lo}', str(lo)).replace('{hi}', str(hi))
    need, keep_open = spoken(spec), left_open(spec)
    task = json.dumps({
        'meeting': spec['meeting'], 'date': spec['date'], 'time': spec['start'],
        'people': spec['speakers'], 'brief': spec['brief'],
        'establish': [{'key': k, 'topic': TITLE[k], 'content': v} for k, v in need.items()],
        'leave_open': [TITLE[k] for k in keep_open]}, ensure_ascii=False, indent=1)
    feedback, history = '', []
    for attempt in range(1, 5):
        out = chat_json(TEXT_MODEL, [{'role': 'system', 'content': writer}, {'role': 'user', 'content': task + feedback}], TR_SCHEMA, 'medium')
        ev, problems = check_transcript(spec, out)
        if not problems:
            issues = audit_transcript(spec, out['segments'])
            problems = [f'{i["key"]}: {i["problem"]}' for i in issues]
        history.append(problems)
        if not problems:
            break
        feedback = '\n\nAn earlier draft was rejected. Write a new one that avoids these problems:\n- ' + '\n- '.join(problems)
    rng, t, segments = random.Random(spec['id'] + 't'), random.Random(spec['id']).uniform(1.5, 6), []
    for s in out['segments']:
        segments.append({'timeSeconds': round(t, 2), 'speaker': s['speaker'], 'text': s['text'].strip()})
        t += len(s['text'].split()) / rng.uniform(2.3, 3.1) + rng.uniform(0.25, 1.8)  # speaking rate plus pause
    (d / 'input').mkdir(parents=True, exist_ok=True)
    (d / 'input/transcript.json').write_text(json.dumps({'meetingName': spec['meeting'], 'segments': segments}, indent=2, ensure_ascii=False) + '\n')
    with LOCK:
        state = load_state(spec)
        state['transcript'] = {'writer': TEXT_MODEL, 'auditor': AUDIT_MODEL, 'target': [lo, hi], 'attempts': attempt, 'rejected_drafts': history[:-1], 'open_issues': problems,
                               'evidence': ev, 'speakers': out['speakers']}
        save_state(spec, state)
    print(f'  transcript {spec["id"]}: {len(segments)} segments, {attempt} attempt(s)' + (f' OPEN ISSUES {problems}' if problems else ''), flush=True)


# ---------- photos ----------

STYLE = {
    'phone': 'Candid, unedited smartphone photo taken by a field technician during a home energy site visit in Germany. Handheld, slightly off-axis framing, available light, mild sensor noise. ',
    'DJI': 'Unedited photo from a small consumer camera drone, taken by a technician during a home energy site visit in Germany. Slightly tilted, ordinary daylight. ',
}
STYLE_END = ' Photorealistic, realistic proportions, authentic German residential architecture and building services hardware. No captions, watermarks, borders, overlays or added lettering. Unless explicitly described above, the picture contains no heat pump or air-conditioning outdoor unit and no solar panels.'

QA = """You check a field photo for a documentation archive. Required content: {show}.
ok is true only if a careful viewer would agree the photo shows this, it looks like a real photograph (not an illustration or render) and it has no caption overlay or watermark. If the requirement says a number or text is legible, ok only if you can read exactly that text in the photo.
ok is also false if the photo shows a heat pump or air-conditioner outdoor unit, or solar panels on a roof or wall, that the required content does not mention.
observed: one sentence on what the photo shows, including any numbers or model names you can read."""


def post_process(im, how):
    if how == 'blur':  # camera shake: average of diagonally shifted copies
        acc = im.copy()
        for i in range(1, 28):
            acc = Image.blend(acc, ImageChops.offset(im, i, i // 3), 1 / (i + 1))
        return acc
    if how == 'dark':
        return ImageEnhance.Brightness(im).enhance(0.3)
    return im


def photo_quality(p):
    return p.get('quality') or ('high' if HIGH_SLOTS & set(p['slots']) and p.get('post') not in ('blur', 'dark') else 'medium')


def make_photo(spec, p, name, redo=False):
    out = case_dir(spec) / 'input/photos' / name
    quality = photo_quality(p)
    with LOCK:
        prev = load_state(spec)['photos'].get(p['k'])
    if (not redo and out.exists() and prev and prev.get('quality', 'medium') == quality
            and prev.get('jpeg') == p.get('jpeg') and (prev.get('qa') or {}).get('ok', True)):
        return
    cam = 'DJI' if p.get('cam') == 'DJI' else 'phone'
    body = {'model': IMAGE_MODEL, 'prompt': STYLE[cam] + p['prompt'] + STYLE_END, 'quality': quality, 'output_format': 'jpeg',
            'size': '1536x1024' if p.get('aspect') == 'l' else '1024x1536'}
    # Apply messenger-style compression at generation time, before checking legibility.
    if 'jpeg' in p:
        assert not p.get('post')
        body['output_compression'] = p['jpeg']
    check = p.get('show')
    # Withhold exact identifiers from the reviewer to avoid leading its OCR.
    for token in p.get('read', []):
        assert token in check
        check = check.replace(token, '(transcribe it in observed)')
    qa = None
    for attempt in range(1, 4):
        raw = base64.b64decode(api('images/generations', body)['data'][0]['b64_json'])
        if 'jpeg' in p:
            # Use the suite's normal JPEG export. Keep generation details in meta.json only.
            buf = io.BytesIO()
            Image.open(io.BytesIO(raw)).convert('RGB').save(buf, 'JPEG', quality=88)
            raw = buf.getvalue()
        if not check:
            break
        qa = chat_json(AUDIT_MODEL, [{'role': 'user', 'content': [
            {'type': 'text', 'text': QA.format(show=check)},
            {'type': 'image_url', 'image_url': {'url': 'data:image/jpeg;base64,' + base64.b64encode(raw).decode(), 'detail': 'high'}}]}],
            obj(ok={'type': 'boolean'}, observed=STR), 'low')
        if not all(token in qa['observed'].replace(' ', '') for token in p.get('read', [])):
            qa['ok'] = False
        if qa['ok']:
            break
    out.parent.mkdir(parents=True, exist_ok=True)
    if 'jpeg' in p:
        out.write_bytes(raw)
    else:
        post_process(Image.open(io.BytesIO(raw)).convert('RGB'), p.get('post')).save(out, 'JPEG', quality=88)
    with LOCK:
        state = load_state(spec)
        state['photos'][p['k']] = {'quality': quality, 'attempts': attempt, 'qa': qa, 'auditor': AUDIT_MODEL}
        if 'jpeg' in p:
            state['photos'][p['k']]['jpeg'] = p['jpeg']
        save_state(spec, state)
    print(f'  photo {spec["id"]}/{name} ({p["k"]}, {quality}): {attempt} attempt(s)' + ('' if not qa or qa['ok'] else f' QA FAILED: {qa["observed"]}'), flush=True)


def make_duplicate(spec, p, names):
    """A second shot of the same subject a moment later: slightly shifted crop of the original."""
    out = case_dir(spec) / 'input/photos' / names[p['k']]
    src = case_dir(spec) / 'input/photos' / names[p['post'][4:]]
    if src.exists() and (not out.exists() or out.stat().st_mtime < src.stat().st_mtime):  # redo when the original was regenerated
        im = Image.open(src)
        w, h = im.size
        im.crop((14, 9, w - 6, h - 11)).resize((w, h), Image.LANCZOS).save(out, 'JPEG', quality=86)


# ---------- ground truth ----------

def resolve(it, v):
    def part(x):
        hits = [p for p in it['parts'] if p['text'] == x] or [p for p in it['parts'] if x.lower() in p['text'].lower()]
        assert len(hits) == 1, f'{it["title"]}: option {x!r} is not unique'
        return hits[0]['id']
    if it['type'] == 'Radio':
        return part(v)
    if it['type'] == 'Checkbox':
        return [p['id'] for p in it['parts']] if v == 'all' else [part(x) for x in v]
    return v


def build_expected(spec, names, tr_ev):
    facts, items = spec['facts'], {}
    by_slot = lambda slot: [names[p['k']] for p in spec['photos'] if slot in p['slots'] and p.get('role') != 'duplicate']
    photo_ev = lambda keys: [{'type': 'photo', 'file': names[k]} for k in keys]
    for bi, it in ITEMS:
        if it['type'] not in FILLABLE:
            continue
        if not in_scope(spec, bi):
            items[it['id']] = {'status': 'not_applicable', 'note': f'{CHECKLIST["blocks"][bi % 2]["name"]} is not part of this visit.'}
            continue
        if it['type'] == 'Image':
            slots = {pt['id']: PART_SLOT[pt['id']] for pt in it['parts']}
            value = {pid: by_slot(s) for pid, s in slots.items() if by_slot(s)}
            ov = next((facts[s] for s in slots.values() if s in facts), {})
            empty = [pt['title'] for pt in it['parts'] if pt['id'] not in value]
            na = next((s for s in slots.values() if s in NA_IF_NO and norm(facts.get(NA_IF_NO[s])).get('v') == 'No'), None)
            out = {'value': value, 'status': ov.get('s') or ('filled' if value else 'not_applicable' if na else 'missing')}
            ev = [{'type': 'photo', 'file': f} for fs in value.values() for f in fs] + photo_ev(ov.get('ph', []))
            note = ov.get('note') or ('Nothing to photograph: not present.' if out['status'] == 'not_applicable' else 'No photo for: ' + '; '.join(empty) + '.' if empty else None)
        else:
            k = ITEM_KEY[it['id']]
            f = norm(facts.get(k))
            out = {'status': f.get('s', 'filled')}
            if 'v' in f:
                out['value'] = resolve(it, f['v'])
            ev = [{'type': 'transcript', **tr_ev[k]}] if k in tr_ev else []
            if 'ex' in f:
                ev.append({'type': 'transcript', 'file': 'extra/' + f['ex']['file'], 'quote': f['ex']['quote']})
            ev += photo_ev(f['ph']) if 'ph' in f else [{'type': 'photo', 'file': x} for x in by_slot(RELATED.get(k)) if out['status'] == 'filled']
            note = f.get('note') or {'missing': 'Not covered during the visit.', 'not_applicable': 'Does not apply to this property.'}.get(out['status'])
        if ev:
            out['evidence'] = ev
        if note:
            out['note'] = note
        items[it['id']] = out
    return {'items': items, 'flags': spec['flags']}


def readable(it, f):
    v, parts = f.get('value'), {p['id']: p.get('text') or p.get('title') for p in it.get('parts', [])}
    if it['type'] == 'Radio':
        return parts.get(v)
    if it['type'] == 'Checkbox' and v is not None:
        return [parts[x] for x in v]
    if it['type'] == 'Image' and v is not None:
        return {parts[k]: fs for k, fs in v.items()}
    return v


def finish_case(spec):
    """Writes extra sources, expected.json and meta.json from the spec and what was generated."""
    d, names, state = case_dir(spec), photo_names(spec), load_state(spec)
    for p in spec['photos']:
        if p.get('post', '').startswith('dup:'):
            make_duplicate(spec, p, names)
    for stale in set(x.name for x in (d / 'input/photos').glob('*')) - set(names.values()):
        (d / 'input/photos' / stale).unlink()
    for fname, text in spec.get('extra', {}).items():
        (d / 'input/extra').mkdir(exist_ok=True)
        (d / 'input/extra' / fname).write_text(text)
    tr = state.get('transcript', {})
    expected = build_expected(spec, names, tr.get('evidence', {}))
    (d / 'expected.json').write_text(json.dumps(expected, indent=2, ensure_ascii=False) + '\n')

    by_id = {it['id']: it for _, it in ITEMS}
    key_items = []
    for k in spec['assert']['keys']:
        ids = [i for i, kk in ITEM_KEY.items() if kk == k] or sorted({it['id'] for _, it in ITEMS for pt in it.get('parts', []) if PART_SLOT.get(pt['id']) == k})
        for i in ids:
            if expected['items'][i]['status'] != 'not_applicable' or spec['scope'] == 'both':
                key_items.append({'key': k, 'item_id': i, 'title': by_id[i]['title'], 'status': expected['items'][i]['status'],
                                  'value': readable(by_id[i], expected['items'][i])})
    # A resumed generation must not relabel an older asset with today's configured model.
    checkers = sorted({v.get('auditor', 'gpt-6.2-astra') for k, v in state['photos'].items() if k in names and v.get('qa')})
    models = {'transcript': tr.get('writer', 'gpt-6.2-sol'), 'photos': IMAGE_MODEL,
              'photo_check': ', '.join(checkers) or 'gpt-6.2-astra'}
    if 'auditor' in tr:
        models['transcript_check'] = tr['auditor']
    qa_failed = [names[k] for k, v in state['photos'].items() if k in names and v.get('qa') and not v['qa']['ok']]
    meta = {
        'id': spec['id'], 'title': spec['title'], 'category': spec['category'], 'scope': spec['scope'],
        'edge_cases': spec['edge_cases'], 'visit_date': spec['date'],
        'appointment': spec['appointment'],
        'people': spec['speakers'], 'speakers': tr.get('speakers', []),
        'extra_sources': sorted('extra/' + f for f in spec.get('extra', {})),
        'photos': {names[p['k']]: {
            'key': p['k'], 'role': p.get('role', 'site'), 'slots': p['slots'], 'quality': photo_quality(p),
            'shows': p.get('show') or p.get('prompt') or f'second shot of {names[p["post"][4:]]}',
            **({'degraded': p['post']} if p.get('post') in ('blur', 'dark') else {}),
            **({'duplicate_of': names[p['post'][4:]]} if p.get('post', '').startswith('dup:') else {}),
            **({'qa': state['photos'][p['k']]['qa']} if state['photos'].get(p['k'], {}).get('qa') else {})} for p in spec['photos']},
        'key_assertions': {
            'items': key_items,
            'flags_any_of': spec['assert']['flags'],
            'must_stay_unassigned': [names[p['k']] for p in spec['photos'] if p.get('role') == 'distractor'],
            'optional_duplicates': [names[p['k']] for p in spec['photos'] if p.get('role') == 'duplicate'],
            'expected_flags': spec['flags']},
        'generation': {'models': models,
                       'transcript_target_segments': spec.get('segments', SEGMENTS),
                       'transcript_attempts': tr.get('attempts'), 'rejected_drafts': tr.get('rejected_drafts', []),
                       'open_issues': tr.get('open_issues', ['transcript not generated']) + [f'photo check failed: {f}' for f in qa_failed]
                       + [f'photo not generated: {n}' for n in names.values() if not (d / 'input/photos' / n).exists()]},
    }
    (d / 'meta.json').write_text(json.dumps(meta, indent=2, ensure_ascii=False) + '\n')
    counts = {s: sum(1 for f in expected['items'].values() if f['status'] == s) for s in ('filled', 'missing', 'conflict', 'needs_human', 'not_applicable')}
    return {'id': spec['id'], 'title': spec['title'], 'category': spec['category'], 'scope': spec['scope'], 'edge_cases': spec['edge_cases'],
            'input': f'cases/{spec["id"]}/input', 'expected': f'cases/{spec["id"]}/expected.json', 'meta': f'cases/{spec["id"]}/meta.json',
            'segments': len(json.loads((d / 'input/transcript.json').read_text())['segments']) if (d / 'input/transcript.json').exists() else 0,
            'photos': len(list((d / 'input/photos').glob('*'))), 'extra_sources': meta['extra_sources'],
            'expected_status_counts': counts, 'flags': len(spec['flags']), 'open_issues': meta['generation']['open_issues']}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--cases', default='')
    ap.add_argument('--redo-transcripts', action='store_true')
    ap.add_argument('--redo-photos', action='store_true')
    ap.add_argument('--workers', type=int, default=10)
    a = ap.parse_args()
    snapshot_golden()
    specs = json.loads((ROOT / 'specs.json').read_text())
    todo = [s for s in specs if not a.cases or s['id'] in a.cases.split(',')]
    for s in todo:
        (case_dir(s) / 'input/photos').mkdir(parents=True, exist_ok=True)
        assert not banned_hits(s['meeting'] + ' '.join(s.get('extra', {}).values())), s['id']

    def guarded(fn, *args):
        try:
            fn(*args)
        except Exception as e:  # one refused image must not stop the other 150
            print(f'  FAILED {fn.__name__} {args[0]["id"]}: {e}', flush=True)

    with ThreadPoolExecutor(a.workers) as pool:
        for s in todo:
            pool.submit(guarded, make_transcript, s, a.redo_transcripts)
        for s in todo:
            names = photo_names(s)
            for p in s['photos']:
                if not p.get('post', '').startswith('dup:'):
                    pool.submit(guarded, make_photo, s, p, names[p['k']], a.redo_photos)

    # A targeted run must not rewrite unrelated visits or prune their camera rolls.
    manifest = ROOT / 'manifest.json'
    prior = {c['id']: c for c in json.loads(manifest.read_text())['cases']} if manifest.exists() else {}
    for spec in todo:
        prior[spec['id']] = finish_case(spec)
    cases = [{**prior[s['id']], 'visit_date': s['date'], 'appointment': s['appointment']}
             for s in specs if s['id'] in prior]
    (ROOT / 'manifest.json').write_text(json.dumps({
        'checklist': 'datasets/checklist/checklist.example.en.json', 'cases': cases,
        'totals': {'cases': len(cases), 'photos': sum(c['photos'] for c in cases), 'segments': sum(c['segments'] for c in cases)}}, indent=2, ensure_ascii=False) + '\n')
    bad = {c['id']: c['open_issues'] for c in cases if c['open_issues']}
    print(f'{len(cases)} cases, {sum(c["photos"] for c in cases)} photos, {sum(c["segments"] for c in cases)} segments')
    for cid, issues in bad.items():
        print('OPEN', cid, issues)
    sys.exit(1 if bad else 0)


if __name__ == '__main__':
    main()
