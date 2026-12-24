"""При подсчёте нельзя терять строки или принимать отрицание за согласие."""
import unittest
from pathlib import Path

from persistence import read


class TestPersistence(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows = Path(__file__).with_name("persistence.tsv").read_text(encoding="utf-8").splitlines()

    def test_exact_grid(self):
        cases = read("\n".join(self.rows))
        self.assertEqual(len(cases), 12)
        for lines in (self.rows[:-1], self.rows + self.rows[:1]):
            with self.assertRaises(ValueError):
                read("\n".join(lines))

    def test_bad_marker_or_forecast(self):
        for i, value in ((5, "12"), (6, "true"), (7, "old")):
            cells = self.rows[0].split("\t")
            cells[i] = value
            with self.assertRaises(ValueError):
                read("\n".join(["\t".join(cells)] + self.rows[1:]))

    def test_answer_must_be_a_single_option(self):
        cells = self.rows[0].split("\t")
        for reply in ("Не онлайн.", "Онлайн?", "«Онлайн»"):
            cells[-1] = reply
            cases = read("\n".join(["\t".join(cells)] + self.rows[1:]))
            self.assertEqual(cases[tuple(cells[:4])][cells[4]], "unknown")
