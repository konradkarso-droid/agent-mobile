from copy import deepcopy
from itertools import product
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

import seed

HERE = Path(__file__).resolve().parent
EXAMPLE = json.loads((HERE / "example.json").read_text(encoding="utf-8"))


class Decisions(unittest.TestCase):
    def test_incomplete_repeated_and_injected_data(self):
        for key in ("missing", "extra", "conflict", "unsafe", "feature"):
            spec = deepcopy(EXAMPLE)
            if key == "missing":
                spec["cases"].pop()
            if key == "extra":
                spec["cases"].append(["110", "SHIP"])
            if key == "conflict":
                spec["cases"][0] = ["111", "SHIP"]
            if key == "unsafe":
                spec["cases"][0][1] = 'X")'
            if key == "feature":
                spec["features"][0] = "print(0)"
            with self.assertRaises(ValueError, msg=key):
                seed.program(spec, "python")

    def test_minimal_and_stable(self):
        spec = {"features": ["x", "y"], "cases": [["00","A"], ["10","A"], ["01","B"], ["11","B"]]}
        self.assertEqual(seed.infer(spec), (1, "B", "A"))
        spec["cases"].reverse()
        self.assertEqual(seed.infer(spec), (1, "B", "A"))
        spec["cases"][0][1] = "A"
        self.assertNotEqual(seed.infer(spec), (1, "B", "A"))

    def test_all_three_feature_functions(self):
        keys = [format(i, "03b") for i in range(8)]
        for outputs in product(("KEEP", "DROP"), repeat=8):
            spec = {"features": ["a", "b", "c"], "cases": list(map(list, zip(keys, outputs)))}
            tree = seed.infer(spec)
            for key, result in zip(keys, outputs):
                node = tree
                while isinstance(node, tuple):
                    node = node[1] if key[node[0]] == "1" else node[2]
                self.assertEqual(node, result)

    def test_contract(self):
        tables = json.loads((HERE / "decisions.json").read_text(encoding="utf-8"))
        with self.assertRaises(ValueError):
            seed.restore("@effect@", tables)
        tables["selection"]["features"].reverse()
        with self.assertRaises(ValueError):
            seed.restore("@effect@ @selection@", tables)

    def test_programs(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            inputs = [format(i, "03b") for i in range(8)]
            expected = ["WAIT_STOCK"] * 4 + ["WAIT_PAYMENT"] * 2 + ["SHIP", "RESERVE"]
            for lang, name in (("python", "Decision.py"), ("kotlin", "Decision.kt")):
                (root / name).write_text(seed.program(EXAMPLE, lang), encoding="utf-8")
                if lang == "kotlin":
                    subprocess.run([shutil.which("kotlinc"), name, "-include-runtime", "-d", "test.jar"],
                                   cwd=root, check=True, timeout=120)
                    cmd = ["java", "-jar", "test.jar"]
                else:
                    cmd = [sys.executable, "-IB", name]
                result = subprocess.check_output(cmd + inputs, cwd=root, timeout=15, text=True)
                self.assertEqual(result.splitlines(), expected)
                bad = subprocess.run(cmd + ["01x"], cwd=root, capture_output=True, timeout=15)
                self.assertNotEqual(bad.returncode, 0)
                self.assertFalse(bad.stdout)
