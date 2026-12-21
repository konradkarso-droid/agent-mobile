"""Два словаря на реальном ядре. Кандидаты ни на одном языке не исполняются."""

import json
from pathlib import Path
import tempfile
import unittest

import dictionaries as pair


class DictionaryTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.manifest = self.root / "project.json"
        self.ref = self.root / "shared.json"
        self.dest = self.root / "model"

    def prepare(self, language="python"):
        ext = "py" if language == "python" else "kt"
        self.paths = [name + "." + ext for name in ("own", "other", "observed", "test")]
        a, b, c, d = self.paths
        for manifest, paths in [(self.manifest, [a, c, d]), (self.ref, [b])]:
            manifest.write_text(json.dumps(dict(project="demo", languages=[language], files=paths)))
        self.code = [
            'def f(x): return x\ndef more(x): return x * 2\n',
            'def f(x): return 0\n',
            'def f(x): return 1 + x\ndef g(x): return 4 - x\n',
            'def h(x): return 0 * x\n',
        ] if ext == "py" else [
            'fun a(x: Int): Int = x\nfun b(x: Int): Int = x * 2',
            'fun b(x: Int): Int = 0',
            'fun c(x: Int): Int = 1 + x\nfun d(x: Int): Int = 4 - x',
            'fun e(x: Int): Int = 0 * x',
        ]
        for path, code in zip(self.paths, self.code):
            (self.root / path).write_text(code)

    def train(self, language="python"):
        return pair.build(self.manifest, language, [self.paths[2]], [self.paths[3]], self.dest, self.ref)

    def choice(self):
        return pair.predict(self.dest, "python", ["KW_return", "NAME"])

    def test_wins_and_replay(self):
        self.prepare()
        result = self.train()
        self.assertGreater(result["delegated"], 0)
        self.assertGreater(result["gains"], 0)
        self.assertGreaterEqual(result["three_after"], result["three_before"])
        actual = pair.predict(self.dest, "python", ["COLON", "KW_return"])
        self.assertEqual(actual["reason"], "mirror")
        self.assertEqual(actual["expected"], "NUMBER")
        self.assertEqual(actual["shortlist"], ["NUMBER", "NAME"])
        self.assertEqual(actual["evidence"]["reference"], 2)
        self.assertEqual(actual, pair.predict(self.dest, "python", ["COLON", "KW_return"]))
        self.assertEqual(self.choice()["reason"], "shorter_context")

    def test_duplicate_and_tie(self):
        self.prepare()
        (self.root / self.paths[2]).write_text(
            "def a(z): return 3 + z\ndef b(w): return 9 + w\ndef c(y): return y + 1\n")
        result = self.train()
        self.assertEqual(result["units"]["mirror"], 2)
        actual = pair.predict(self.dest, "python", ["COLON", "KW_return"])
        self.assertEqual(actual["evidence"], dict(project=1, reference=1, neither=0))
        self.assertEqual(actual["expected"], "NAME")

    def test_control_does_not_train(self):
        self.prepare()
        first = self.train()
        folder = self.dest
        self.dest = self.root / "new"
        (self.root / self.paths[-1]).write_text('def x(y): return y - 9\n')
        second = self.train()
        self.assertEqual(first["key"], second["key"])
        self.assertEqual(second["gains"], 0)
        for part in pair.PARTS:
            self.assertEqual((folder / part).read_bytes(), (self.dest / part).read_bytes())

    def test_reject_leak_and_overwrite(self):
        self.prepare()
        control = self.root / self.paths[-1]
        for duplicate in self.code[:-1]:
            control.write_text(duplicate)
            with self.assertRaises(ValueError):
                self.train()
            self.assertFalse(self.dest.exists())
        control.write_text(self.code[-1])
        self.train()
        with self.assertRaises(FileExistsError):
            self.train()

    def test_damage_and_language(self):
        self.prepare()
        self.train()
        with self.assertRaises(ValueError):
            pair.predict(self.dest, "kotlin", ["fun", "simple_identifier"])
        for part in pair.PARTS:
            path = self.dest / part
            data = path.read_bytes()
            path.write_bytes(data[:-1])
            with self.assertRaises(ValueError):
                self.choice()
            path.write_bytes(data)
        with self.assertRaises(ValueError):
            pair.predict(self.dest, "python", ["\n", "NAME"])

    def test_project_keeps_initiative(self):
        self.prepare()
        path = self.root / self.paths[0]
        path.write_text(self.code[0] + "def third(x): return x - 5\n")
        self.train()
        actual = pair.predict(self.dest, "python", ["COLON", "KW_return"])
        self.assertEqual(actual["reason"], "project")
        self.assertEqual(actual["expected"], "NAME")
        self.assertEqual(actual["evidence"]["reference"], 0)
        empty = pair.predict(self.dest, "python", ["UNSEEN", "UNSEEN"])
        self.assertIsNone(empty["expected"])
        self.assertEqual(empty["shortlist"], [])

    def test_replacing_history_fails_even_with_new_checksum(self):
        self.prepare()
        self.train()
        old = self.dest / "mirror.gz"
        (self.root / self.paths[2]).write_text("def f(x): return 3 + x\n")
        self.dest = self.root / "replacement"
        self.train()
        (self.dest / "mirror.gz").write_bytes(old.read_bytes())
        path = self.dest / "index.json"
        data = json.loads(path.read_bytes())
        data["hashes"]["mirror.gz"] = pair.digest(old.read_bytes())
        path.write_text(json.dumps(data))
        with self.assertRaises(ValueError):
            self.choice()

    def test_kotlin(self):
        self.prepare("kotlin")
        result = self.train("kotlin")
        self.assertEqual(result["units"], dict(project=2, reference=1, mirror=2, control=1))
        actual = pair.predict(self.dest, "kotlin", ["type_identifier", "="])
        self.assertEqual(actual["reason"], "mirror")
        self.assertEqual(actual["expected"], "integer_literal")
        self.assertIn("simple_identifier", actual["shortlist"])
        self.assertGreater(result["gains"], 0)


if __name__ == "__main__":
    unittest.main()
