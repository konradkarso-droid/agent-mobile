"""Проверки импликаций, разных путей вывода, отзыва и нехватки проверок."""
from itertools import permutations, product
import unittest

from gate_cascade import (CHAIN, TOGETHER, INDEX, WORLDS, Fact, candidates,
                          decide, forced, propagate, reconcile)
from gate_cascade_study import Pending, fact, measure, reversed_link, schedule, shared_error


class CascadeTest(unittest.TestCase):
    def test_only_if_is_not_equivalence(self):
        for role, answer, expected in (
                (0, False, (False, False, False)), (0, True, (True, None, None)),
                (1, True, (True, True, None)), (1, False, (None, False, False)),
                (2, True, (True, True, True)), (2, False, (None, None, False))):
            self.assertEqual(decide(CHAIN, [fact(role, answer)]).values, expected)

    def test_first_question_depends_on_budget(self):
        self.assertEqual(decide(CHAIN, ()).question, 1)
        self.assertEqual(decide(CHAIN, (), remaining=1).question, 0)
        self.assertEqual(decide(CHAIN, [fact(0, False)], remaining=0).status, "DRAFT")
        for state in (decide(CHAIN, [fact(0, True)], remaining=0), decide(CHAIN, (), remaining=0)):
            self.assertIsNone(state.draft("python"))
            self.assertEqual(state.status, "DEFERRED")
            self.assertIsNone(state.question)

    def test_no_votes_from_cycle_or_copies(self):
        cycle = CHAIN + ((0, 2),)
        x = fact(1, True)
        y = fact(2, True)
        self.assertEqual(decide(cycle, ()).values, (None,) * 3)
        self.assertEqual(decide(cycle, [x, x, x]).roots, ((x.source,),) * 3)
        self.assertEqual(decide(cycle, [x, y]).roots, ((x.source, y.source),) * 3)
        self.assertEqual(decide(cycle, [y]).roots, ((y.source,),) * 3)
        self.assertEqual(decide((), [y]).values, (None, None, True))

    def test_retraction_and_conflict(self):
        a, b = fact(0, False), fact(2, True)
        clash = decide(CHAIN, [a, b])
        self.assertEqual(clash.status, "CONFLICT")
        self.assertEqual(clash.dispute, (a, b))
        self.assertIsNone(clash.draft("kotlin"))
        self.assertEqual(decide(CHAIN, [b]).values, (True,) * 3)
        self.assertEqual(decide(CHAIN, ()).values, (None,) * 3)

    def test_independent_first_opinion(self):
        raw = [fact(0, False)]
        bad = propagate(((0, 1), (2, 1)), raw)
        view = reconcile(bad, candidates(CHAIN, raw), CHAIN, raw)
        self.assertIsNone(view.draft("kotlin"))
        self.assertEqual(view.status, "DISAGREE")
        self.assertEqual(shared_error(CHAIN)["blocked_copies"], 12)
        stats = reversed_link()
        self.assertGreater(stats["hidden_wrong_drafts"], 0)
        self.assertEqual(stats["hidden_wrong_drafts"], stats["caught_wrong_drafts"])

    def test_partial_views(self):
        a, b = fact(0, True), fact(1, False)
        for f in (a, b):
            self.assertEqual(decide(CHAIN, [f]).status, "ASK")
        self.assertEqual(decide(CHAIN, [a, b]).values, (True, False, False))
        self.assertEqual(measure(())["combined"], measure(())["separate"])
        self.assertEqual(measure(TOGETHER)["combined"], 2)

    def test_all_directed_graphs_and_evidence(self):
        # Шесть возможных стрелок. Для каждого правила допускаем оба
        # взаимоисключающих ответа, один из них или полное отсутствие данных.
        edges = tuple(permutations(INDEX, 2))
        inputs = tuple(product(INDEX, (False, True)))
        for graph in range(64):
            links = tuple(edge for k, edge in enumerate(edges) if graph & (1 << k))
            for mask in range(64):
                facts = tuple(Fact(str(k), i, b) for k, (i, b) in enumerate(inputs) if mask & (1 << k))
                rows = tuple(r for r in WORLDS if all(r[f.role] == f.answer for f in facts)
                             and not any(r[a] and not r[b] for a, b in links))
                view = decide(links, facts)
                if not rows:
                    self.assertEqual(view.status, "CONFLICT")
                    self.assertEqual(len(view.dispute), 2)
                    self.assertFalse(candidates(links, view.dispute))
                    continue
                self.assertEqual(view.values, forced(rows))
                self.assertEqual(view, decide(reversed(links), reversed(facts)))
                self.assertEqual(view.status, "DRAFT" if len(rows) == 1 else "ASK")
                if view.question is not None:
                    self.assertEqual({row[view.question] for row in rows}, {False, True})

    def test_missing_and_invalid_are_not_negative_answers(self):
        for f in (lambda: Fact("", 0, False), lambda: fact(True, False), lambda: fact(1, None),
                  lambda: decide([(1, 3)], ()), lambda: decide(CHAIN, (True,)),
                  lambda: decide(CHAIN, (), remaining=-1)):
            with self.assertRaises(ValueError):
                f()

    def test_waiting_cannot_issue_a_verdict(self):
        tickets = [Pending(0, 0, fact(0, True), 1)]
        tickets.extend(Pending(i + 1, i, fact(0, False), 3) for i in range(5))
        a, b = (schedule(tickets, mode, 5) for mode in ("impact", "age"))
        self.assertIn(tickets[0], a[1])
        self.assertNotIn(tickets[0], b[1])
        for chosen, waiting in (a, b):
            self.assertEqual(len(chosen), 5)
            self.assertEqual(len(waiting), 1)
            self.assertTrue(all(t.since <= now for now, t in chosen))
            self.assertEqual(len(set(t for _, t in chosen)), 5)


if __name__ == "__main__":
    unittest.main()
