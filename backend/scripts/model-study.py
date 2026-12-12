#!/usr/bin/env python3
"""Run the fixed study on one prebuilt Docker Compose eval image. Outputs stay under data/eval."""
from argparse import ArgumentParser
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
import json
from pathlib import Path
import subprocess

BACKEND = Path(__file__).resolve().parents[1]
SUITE = BACKEND.parent / 'test-suite'
CASES = ["case-05","case-41","case-46","case-53","case-09","case-43","case-47","case-54","case-29","case-44","case-50","case-37"]
SOL, ASTRA = 'gpt-6.2-sol', 'gpt-6.2-astra'
VARIANTS = {
    # Text, vision (including OCR), default effort, visual triage effort, direct conflict photos.
    'control': (SOL, ASTRA, 'medium', 'low', False),
    'direct': (SOL, ASTRA, 'medium', 'low', True),
    'astra63': ('gpt-6.3-astra', 'gpt-6.3-astra', 'medium', 'low', True),
    'terra': ('gpt-6.1-terra', 'gpt-6.1-terra', 'medium', 'low', True),
    'luna': ('gpt-6-luna', 'gpt-6-luna', 'medium', 'low', True),
    'sol-high': (SOL, SOL, 'high', 'high', True),
    'sol': (SOL, SOL, 'medium', 'low', True),
    'astra62': (ASTRA, ASTRA, 'medium', 'low', True),
}
FOLLOW_UP = {'review-astra': ('gpt-6.3-astra', 'medium'), 'review-sol': (SOL, 'high')}


def fingerprint():
    files = [p for case in CASES for p in (SUITE / 'cases' / case).rglob('*') if p.is_file()]
    for group in ('checklist', 'terminology'):
        files.extend(p for p in (BACKEND.parent / 'datasets' / group).rglob('*') if p.is_file())
    files.append(SUITE / 'specs.json')
    return {str(p.relative_to(BACKEND.parent)): sha256(p.read_bytes()).hexdigest() for p in sorted(files)}


def run(root, variant, ids, worker, compose=None):
    standard = 'direct' if variant in FOLLOW_UP else variant.removeprefix('masked-')
    text, vision, effort, visual_effort, images = VARIANTS[standard]
    output = root / variant
    output.mkdir(exist_ok=True)
    env = dict(JAVA_TOOL_OPTIONS='-Xmx896m', LANGFUSE_ENABLED='false',
               OPENAI_TEXT_MODEL=text, OPENAI_VISION_MODEL=vision, OPENAI_OCR_MODEL=vision,
               OPENAI_REASONING_EFFORT=effort, OPENAI_OCR_EFFORT=effort, OPENAI_VISION_EFFORT=visual_effort,
               OPENAI_CONFLICT_IMAGES=str(images).lower(), EVAL_GRADER_MODEL='gpt-5.5', EVAL_GRADER_EFFORT='medium',
               PIPELINE_CACHE_AI_RESPONSES=str(standard in ('control', 'direct')).lower(),
               PIPELINE_MAX_VISION_CONCURRENCY='3', PIPELINE_MAX_SYNTHESIS_CONCURRENCY='3')
    env['OPENAI_CONFLICT_MODEL'] = text
    env['OPENAI_CONFLICT_EFFORT'] = effort
    if variant in FOLLOW_UP:
        env['OPENAI_CONFLICT_MODEL'], env['OPENAI_CONFLICT_EFFORT'] = FOLLOW_UP[variant]
    cmd = (compose or ['docker', 'compose', '--profile', 'eval']) + [
        'run', '--rm', '--no-deps', '-T', '-v', f'{output}:/results']
    for k, v in env.items():
        cmd.extend(['-e', f'{k}={v}'])
    cmd.extend(['eval', '--logging.level.de.pitpath.sitevisit.ai.OpenAiClient=DEBUG',
                '--app.pipeline.cache-scope=study-' + root.name,
                '--cases=' + ','.join(ids), '--label=' + root.name + '-' + variant, '--output-dir=/results'])
    log = root / f'{variant}-{worker}.log'
    with log.open('x') as stream:
        result = subprocess.run(cmd, cwd=BACKEND, stdout=stream, stderr=subprocess.STDOUT)
    print(variant, worker, 'exit', result.returncode, flush=True)
    return result.returncode


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('label')
    parser.add_argument('variants', choices=list(VARIANTS) + list(FOLLOW_UP), nargs='+')
    parser.add_argument('--workers', type=int, default=3)
    parser.add_argument('--shards', type=int, default=1)
    args = parser.parse_args()
    if not args.label.replace('-', '').replace('_', '').isalnum() or not 1 <= args.shards <= len(CASES):
        parser.error('Invalid label or shard count')
    root = BACKEND / 'data/eval' / args.label
    root.mkdir(exist_ok=True, parents=True)
    manifest = root / 'protocol.json'
    frozen = dict(cases=CASES, variants=VARIANTS, hashes=fingerprint())
    definition = json.dumps(frozen, indent=2) + '\n'
    if not manifest.exists():
        manifest.write_text(definition)
    if manifest.read_text() != definition:
        parser.error('Study inputs or assignments changed')
    if 'direct' in args.variants and not all((root / 'control' / f'{i}.filled.json').exists() for i in CASES):
        parser.error('Finish the control first to share identical extraction results')
    if any(n in FOLLOW_UP for n in args.variants):
        if not all((root / 'direct' / f'{i}.filled.json').exists() for i in CASES):
            parser.error('Finish the paired direct review before the follow-up')
        extension = root / 'follow-up.json'
        settings = json.dumps(FOLLOW_UP, indent=2) + '\n'
        if extension.exists() and extension.read_text() != settings:
            parser.error('The follow-up settings changed')
        extension.write_text(settings)
    with ThreadPoolExecutor(args.workers) as pool:
        tasks = [pool.submit(run, root, name, CASES[i::args.shards], i)
                 for name in args.variants for i in range(args.shards)]
        results = [task.result() for task in tasks]
    if fingerprint() != frozen['hashes']:
        raise RuntimeError('Study inputs changed during evaluation')
    raise SystemExit(int(any(results)))


if __name__ == '__main__':
    main()
