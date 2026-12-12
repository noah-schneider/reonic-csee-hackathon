import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from report import field_changes, visit_changes
from holdout import HOLDOUT, outcomes, paired, prepare_views, references, summary


def audit(passed, failed, unexpected):
    return {'perField': {'item': {'pass': passed, 'fail': failed, 'unexpected': unexpected}}}


class HoldoutTest(unittest.TestCase):
    def test_frozen_targets_are_complete_and_partial_exports_fail_closed(self):
        labels = references()
        self.assertEqual(len(labels), 24)
        self.assertEqual(sum(len(keys) for _, keys in labels.values()), 193)
        with TemporaryDirectory() as path, self.assertRaisesRegex(ValueError, 'complete holdout'):
            outcomes(Path(path), labels)

    def test_bootstrap_keeps_repeated_questions_with_their_visit(self):
        def result(ok):
            return dict(passed=ok, status='filled' if ok else 'missing')

        # Two copies gained on one visit, one answer lost on another.
        first = summary([dict(before=result(False), after=result(True))] * 2)
        second = summary([dict(before=result(True), after=result(False))])
        self.assertEqual((first['gains'], second['losses']), (2, 1))
        self.assertEqual(paired([first, second]), dict(
            equalVisitMean=dict(before=.5, after=.5), pooledChange95pp=[-100., 100.], improved=1, declined=1))

    def test_matched_views_replace_only_pixels(self):
        with TemporaryDirectory() as path:
            suite = Path(path) / 'visits'
            labels = prepare_views(suite)
            self.assertEqual(len(labels), 16)
            for visit in labels:
                original = HOLDOUT / 'cases' / visit
                changed = suite / 'cases' / visit
                files = [f.relative_to(original) for f in original.rglob('*') if f.is_file()]
                self.assertEqual(set(files), {f.relative_to(changed) for f in changed.rglob('*') if f.is_file()})
                differences = [f for f in files if (original / f).read_bytes() != (changed / f).read_bytes()]
                self.assertEqual(len(differences), 1)
                self.assertEqual(differences[0].suffix, '.jpg')
            with self.assertRaises(FileExistsError):
                prepare_views(suite)


class PairedChangesTest(unittest.TestCase):
    def test_equal_totals_can_hide_a_loss_and_a_grade_change(self):
        with TemporaryDirectory() as root:
            old, new = (Path(root) / name for name in ('old', 'new'))
            for folder in (old, new):
                folder.mkdir()
                for case in ('one', 'two'):
                    value = 'same' if case == 'one' else folder.name
                    fill = dict(items={'item': dict(status='filled', value=value)}, flags=[folder.name])
                    (folder / f'{case}.filled.json').write_text(json.dumps(fill))
            result = field_changes(old, new, audit(['one'], ['two'], ['three']),
                                   audit(['two'], ['one'], ['four']))
        self.assertEqual(result['fields']['item'], dict(fixed=['two'], lost=['one'], sameAnswer=['one'],
                                                       newUnexpected=['four'], clearedUnexpected=['three']))
        self.assertEqual(result['totals']['sameAnswer'], 1)

    def test_rejects_a_changed_applicable_population(self):
        with self.assertRaisesRegex(ValueError, 'Applicable cases changed'):
            field_changes(None, None, audit(['one'], [], []), audit(['two'], [], []))

    def test_visit_means_keep_short_and_long_visits_equal_and_skip_empty_fields(self):
        def case(name, passed, total):
            return dict(id=name, stats={}, totals=dict(passedKeys=passed, keys=total))

        before = dict(cases=[case('long', 7, 10), case('short', 1, 1), case('empty', 0, 0)])
        after = dict(cases=[case('short', 0, 1), case('long', 9, 10), case('empty', 0, 0)])
        summary = visit_changes(before, after)
        self.assertEqual(summary, dict(keys=dict(visits=2, before=.85, after=.45, gained=['long'],
                                                  lost=['short'], unchanged=0)))
        after['cases'][0]['totals']['keys'] += 1
        with self.assertRaisesRegex(ValueError, 'Changed keys denominator'):
            visit_changes(before, after)


if __name__ == '__main__':
    unittest.main()
