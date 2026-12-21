"""Локальный прогноз на типах лексем, включая чтение ранее собранного словаря."""

import gzip
import json
from pathlib import Path
import tempfile
import unittest

import python_spectrum as spectrum


class SpectrumTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.library = root / "tokens.gz"
        self.manifest = root / "project.json"
        # Пропущенный файл Kotlin не нужен для построения Python-словаря.
        self.manifest.write_text(json.dumps(dict(project="test", languages=["python", "kotlin"],
                                                  files=["A.py", "B.py", "absent.kt"])))
        self.train = root / "A.py"
        self.control = root / "B.py"
        self.train.write_text('raise RuntimeError("no execution")\n'
                              'def privateName(arg):\n    # someComment\n    return "privateLiteral"\n'
                              'def repeated(s):\n    return "another"\n')
        self.control.write_text('def echo(text):\n    return text\n')

    def test_roundtrip(self):
        query = ["KW_def", "NAME"]
        original = spectrum.evaluate(self.manifest, "B.py", save=self.library, after=query)
        restored = spectrum.evaluate(self.manifest, "B.py", load=self.library, after=query)
        self.assertEqual(original, restored)
        self.assertEqual(original["training"], 1)
        self.assertEqual(original["prediction"]["expected"], "LPAR")
        self.assertEqual(original["prediction"]["shortlist"], ["LPAR"])
        self.assertGreaterEqual(original["shortlist_hits"], original["matches"])
        content = gzip.decompress(self.library.read_bytes())
        for secret in (b"privateName", b"privateLiteral", b"someComment", b"another", b"echo"):
            self.assertNotIn(secret, content)
        self.assertIn(b"KW_return", content)

    def test_holdout_cannot_train(self):
        a = spectrum.evaluate(self.manifest, "B.py", save=self.library)
        self.control.write_text('def f(a):\n    return "other"\ndef check(a):\n    return a > 9\n')
        b = spectrum.evaluate(self.manifest, "B.py", load=self.library)
        self.assertEqual(a["corpus"], b["corpus"])
        self.assertEqual(b["overlaps"], 1)
        self.assertEqual(b["control"], 1)
        self.control.write_text('def f(a):\n    return "other"\n')
        with self.assertRaises(ValueError):
            spectrum.evaluate(self.manifest, "B.py", load=self.library)

    def test_changed_training_and_corruption(self):
        spectrum.evaluate(self.manifest, "B.py", save=self.library)
        old = self.train.read_text()
        self.train.write_text("def f(x): return x + x")
        with self.assertRaises(ValueError):
            spectrum.evaluate(self.manifest, "B.py", load=self.library)
        self.train.write_text(old)
        self.library.write_bytes(self.library.read_bytes()[:-3])
        with self.assertRaises(ValueError):
            spectrum.evaluate(self.manifest, "B.py", load=self.library)

    def test_refusal_before_publication(self):
        self.train.write_text("def bad(:")
        for path in ["absent.kt", "B.py"]:
            with self.assertRaises(ValueError):
                spectrum.evaluate(self.manifest, path, save=self.library)
            self.assertFalse(self.library.exists())

    def test_no_guess_without_context(self):
        result = spectrum.evaluate(self.manifest, "B.py", after=["UNKNOWN", "UNKNOWN"])
        self.assertIsNone(result["prediction"]["expected"])
        self.assertEqual(result["prediction"]["shortlist"], [])


if __name__ == "__main__":
    unittest.main()
