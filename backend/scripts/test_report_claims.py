import json
from pathlib import Path
import runpy
from tempfile import TemporaryDirectory
import unittest


report = runpy.run_path(str(Path(__file__).with_name('report-claims.py')))
field_changes, visit_changes = report['field_changes'], report['visit_changes']


def audit(passed, failed, unexpected):
    return {'perField': {'item': {'pass': passed, 'fail': failed, 'unexpected': unexpected}}}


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
