import json
import os
import unittest
from unittest.mock import patch

import audit_evidence
import adjudicate
from summarize_reviews import classify
from generate import check_auditor
from readings import matches


class AuditTest(unittest.TestCase):
    def test_blind_adjudication_shows_only_question_wording_and_sources(self):
        key = next(iter(adjudicate.QUESTIONS))
        visit = adjudicate.ROOT / 'cases' / 'case-01' / 'input'
        messages, sources = adjudicate.source_request(visit, [key])
        content = messages[1]['content']
        data = json.loads(content[0]['text'])
        self.assertEqual(set(data), {'statements', 'questions'})
        self.assertEqual(data['questions'], [dict(index=0, **adjudicate.QUESTIONS[key])])
        self.assertNotIn(key, content[0]['text'])
        self.assertNotIn('case-01', content[0]['text'])
        self.assertTrue(sources['photos'])
        self.assertEqual(sum(v['type'] == 'image_url' for v in content), len(sources['photos']))
        for value in content:
            if value['type'] == 'text':
                for filename in sources['photos']:
                    self.assertNotIn(filename, value['text'])

    def test_disagreement_needs_both_sources_and_unique_indices(self):
        sources = dict(segments=1, documents=[], photos=['a.jpg'])
        dispute = dict(index=0, status='active_conflict', answerable=False, photos=[0],
                       statements=[0], reason='Different materials')
        self.assertTrue(adjudicate.validate([dispute], ['question'], sources)['question']['usable'])
        for invalid in [dict(dispute, photos=[]), dict(dispute, statements=[1]), dict(dispute, photos=[-1])]:
            self.assertFalse(adjudicate.validate([invalid], ['question'], sources)['question']['usable'])
        with self.assertRaises(ValueError):
            adjudicate.validate([dispute, dispute], ['question'], sources)
        with self.assertRaises(ValueError):
            adjudicate.validate([], ['question'], sources)

    def test_abstentions_require_independent_agreement_and_a_cited_empty_answer(self):
        sources = dict(segments=1, documents=['email.txt'], photos=['a.jpg'])
        empty = dict(value=None, evidence=[dict(type='photo', file='a.jpg')])
        review = dict(usable=True, answerable=False, status='insufficient', photos=[0], statements=[1])
        dispute = dict(review, status='active_conflict')
        cited = dict(value=None, evidence=empty['evidence'] + [dict(type='transcript', file='extra/email.txt')])
        self.assertEqual(classify(empty, 'needs_human', review, sources), 'justified')
        self.assertEqual(classify(empty, 'needs_human', dict(review, answerable=True), sources), 'answer_available')
        self.assertEqual(classify(empty, 'needs_human', dispute, sources), 'missed_conflict')
        self.assertEqual(classify(empty, 'conflict', dispute, sources), 'unverified')
        self.assertEqual(classify(cited, 'conflict', dispute, sources), 'justified')
        self.assertEqual(classify({}, 'needs_human', review, sources), 'unverified')
        self.assertEqual(classify(dict(empty, value=['partial']), 'needs_human', review, sources), 'value_present')
        self.assertEqual(classify(empty, 'missing', review, sources), 'not_deferred')

    def test_auditor_cannot_reuse_a_dated_detector_or_the_grader(self):
        with patch.dict(os.environ, OPENAI_CONFLICT_MODEL='detector-2026-01-15', EVAL_GRADER_MODEL='grader'):
            check_auditor('separate-reader')
            with self.assertRaises(ValueError):
                check_auditor('old-writer', ['old-writer-2026-03-03'])
            for name in ('detector', 'grader-2026-02-01', '  '):
                with self.assertRaises(ValueError):
                    check_auditor(name)

    def test_blind_request_only_contains_pixels_and_a_constant_prompt(self):
        with patch.object(audit_evidence, 'chat_json', return_value={}) as chat:
            audit_evidence.observe(b'not a real photo', 'auditor')
        model, messages, _, effort = chat.call_args.args
        self.assertEqual((model, effort), ('auditor', 'medium'))
        self.assertEqual(len(messages), 1)
        prompt, image = messages[0]['content']
        self.assertEqual(prompt['text'], audit_evidence.OBSERVE)
        self.assertTrue(image['image_url']['url'].startswith('data:image/jpeg;base64,'))
        self.assertNotIn('case-', json.dumps(messages))

    def test_exact_values_have_boundaries_and_keep_significant_digits(self):
        self.assertTrue(matches('00123', ['1.8.0 00123 kWh']))
        self.assertTrue(matches('1.8.0', ['1.8.0 00123 kWh']))
        self.assertTrue(matches('AB0014', ['AB 0014']))
        for wrong in ['123', '100123', '001230', '00123.4', '3,00123', 'ID00123', '00123a', '00', '']:
            self.assertFalse(matches('00123', [wrong]), wrong)
        self.assertFalse(matches('1.8.0', ['2.8.0']))
        self.assertFalse(matches('00123', ['00', '123']))


if __name__ == '__main__':
    unittest.main()
