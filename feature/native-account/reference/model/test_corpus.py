"""Tests of replay.py --check-corpus using an isolated two-trace export."""
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import export
import replay


class CorpusTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.trace = {'head': {'source': 'v1', 'cut': None}, 'events': ['é']}
        self.rows = []
        for name in ('run/a.json', 'mail/b.json'):
            size = export.write(self.trace, self.root / name)
            self.rows.append(dict(path=name, bytes=size, events=1, cut=None))
        self.index = dict(source='v1', traces=self.rows)
        self.save()

    def save(self):
        (self.root / 'index.json').write_text(json.dumps(self.index), encoding='utf-8')

    def snapshot(self):
        return {p: p.read_bytes() for p in self.root.rglob('*') if p.is_file()}

    def reject(self, message, source='v1'):
        before = self.snapshot()
        with self.assertRaisesRegex(ValueError, message):
            replay.check_corpus(self.root, source)
        self.assertEqual(before, self.snapshot())

    def test_current(self):
        before = self.snapshot()
        self.assertEqual(2, replay.check_corpus(self.root, 'v1'))
        self.assertEqual(before, self.snapshot())

    def test_source_change_and_mixed_export(self):
        self.reject('index.json: source', 'v2')
        self.index['source'] = 'v0'
        self.save()
        self.reject('index.json: source')
        self.index['source'] = 'v1'
        self.save()
        self.trace['head']['source'] = 'v0'
        export.write(self.trace, self.root / 'mail/b.json')
        self.reject('mail/b.json: source')

    def test_inventory(self):
        self.rows.append(self.rows[0])
        self.save()
        self.reject('duplicate path')
        self.rows.pop()
        self.rows.pop()
        self.save()
        self.reject('unindexed.*mail/b.json')
        self.rows.clear()
        self.save()
        self.reject('nonempty')

    def test_unreadable_and_missing(self):
        path = self.root / 'run/a.json'
        path.write_bytes(b'{')
        self.reject('run/a.json')
        path.unlink()
        self.reject('missing trace run/a.json')
        (self.root / 'index.json').write_bytes(b'null')
        self.reject('index.json')

    def test_metadata(self):
        for key, value in [('events', 0), ('bytes', 1), ('cut', {'at': 1})]:
            with self.subTest(key=key):
                original = self.rows[0][key]
                self.rows[0][key] = value
                self.save()
                self.reject('run/a.json: ' + key)
                self.rows[0][key] = original


if __name__ == '__main__':
    unittest.main()
