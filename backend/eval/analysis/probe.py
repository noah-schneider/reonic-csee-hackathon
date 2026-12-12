#!/usr/bin/env python3
"""Build a separate, deliberately impaired reviewer. The normal image and source tree are untouched."""
from concurrent.futures import ThreadPoolExecutor
import json
import subprocess
import sys
import textwrap

from study import BACKEND as backend, fingerprint, run


def probe(label):
    root = (backend / 'data/eval' / label).resolve()
    if not root.is_relative_to(backend / 'data/eval'):
        raise ValueError('Use a study label')
    protocol = json.loads((root / 'protocol.json').read_text())
    assert fingerprint() == protocol['hashes']
    assert all((root / 'direct' / (case + '.filled.json')).exists() for case in protocol['cases'])
    dockerfile = (backend / 'Dockerfile').read_text()
    copy = 'COPY src /build/src'
    file = 'src/main/java/de/pitpath/sitevisit/pipeline/impl/OpenAiConflictReviewer.java'
    before = 'photo.summary(), photo.visualFacts(), readings, photo.qualityDefects()'
    after = '"", List.of(), List.of(), photo.qualityDefects()'
    assert (backend / file).read_text().count(before) == 1 and dockerfile.count(copy) == 1
    # Exact string substitution in the build stage, applied before compilation.
    command = "RUN sed -i 's|photo[.]summary(), photo[.]visualFacts(), readings, photo[.]qualityDefects()|" + after + "|' " + file
    command += " && grep -Fq '" + after + "' " + file
    # Derived comparisons can contain the facts deliberately hidden in this diagnostic.
    leads = "new Request(questions, statements, observations, leads)"
    assert (backend / file).read_text().count(leads) == 1
    command += " && sed -i 's|observations, leads)|observations, List.of())|' " + file
    command += " && grep -Fq 'new Request(questions, statements, observations, List.of())' " + file
    modified = dockerfile.replace(copy, copy + '\n' + command)
    overlay = root / 'missing-observations.yaml'
    overlay.write_text('services:\n  eval:\n    image: site-visit-study:missing-observations\n'
                       '    build: !override\n      context: .\n      dockerfile_inline: |\n' +
                       textwrap.indent(modified, '        ') + '\n')
    compose = ['docker', 'compose', '-f', 'compose.yaml', '-f', str(overlay), '--profile', 'eval']
    subprocess.run(compose + ['build', 'eval'], cwd=backend, check=True)
    with ThreadPoolExecutor(4) as pool:
        jobs = [pool.submit(run, root, name, protocol['cases'][offset::2], offset, compose)
                for name in ('masked-control', 'masked-direct') for offset in range(2)]
        codes = [job.result() for job in jobs]
    assert fingerprint() == protocol['hashes']
    return int(any(codes))


if __name__ == '__main__':
    raise SystemExit(probe(sys.argv[1]))
