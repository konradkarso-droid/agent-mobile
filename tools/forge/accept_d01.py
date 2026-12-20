"""Приёмка закреплённой D01 в свежей копии стенда после start.py --check-host.
Запуск из корня проверяемого agent-mobile. Только локальные тестовые данные.
"""

import hashlib
import json
import os
import sqlite3
import subprocess
import sys
import tempfile
import uuid
from pathlib import Path

if not __debug__:
    raise SystemExit("Отключите оптимизацию Python для проверки утверждений")

stand = Path(os.environ["FORGE_STAND"]).resolve()
d = Path("tools/forge/desktop")
sample = json.loads((d / "order.json").read_text())
good = dict(sample, id=str(uuid.uuid4()))
bad = dict(good, id=str(uuid.uuid4()), tests=[["b", "b"], *good["tests"][1:]])
core = hashlib.sha256(Path("build/forge-core.jar").read_bytes()).hexdigest()
worker = hashlib.sha256((d / "verify_order.py").read_bytes()).hexdigest()

def run(label, job, code):
    with tempfile.TemporaryDirectory() as work:
        path = Path(work) / (label + ".json")
        path.write_text(json.dumps(job), encoding="utf-8")
        p = subprocess.run([sys.executable, "-B", str(d / "stand.py"), str(stand), str(path)],
                           capture_output=True, text=True, timeout=45)
    print(label, "exit", p.returncode, p.stdout.strip(), p.stderr.strip(), flush=True)
    assert p.returncode == code, label
    if code == 2:
        assert "Номер занят другим заказом" in p.stderr and not p.stdout
        return
    receipt = json.loads(p.stdout)
    assert receipt["id"] == "forge-" + job["id"]
    return receipt

first = run("first", good, 0)
assert first["state"] == "done" and first["replay"] is False
r = first["report"]
assert r["initial"] is True and r["passed"] == r["total"] == 3
assert (r["search"], r["nodes"], r["program"]) == ("MATCH", 175, "dadccbbxxd")
assert (r["core"], r["worker"]) == (core, worker)
again = run("replay", good, 0)
assert again == dict(first, replay=True)
run("conflict", dict(bad, id=good["id"]), 2)
negative = run("mismatch", bad, 1)
assert negative["state"] == "mismatch" and negative["replay"] is False
m = negative["report"]
assert m["initial"] is True and (m["passed"], m["total"]) == (2, 3)
assert "program" not in m and (m["core"], m["worker"]) == (core, worker)
assert (m["search"], m["nodes"]) == ("MATCH", 175)
db = stand / ".stand/journal.sqlite3"
with sqlite3.connect(db.as_uri() + "?mode=ro", uri=True) as conn:
    for receipt in (first, negative):
        row = conn.execute("SELECT origin,status,result FROM journal WHERE id=?",
                           (receipt["id"],)).fetchone()
        assert row and row[:2] == ("forge", receipt["state"])
        assert json.loads(row[2]) == receipt["report"]
print("PASS D01 · done 3/3, replay, conflict, mismatch 2/3, journal OK")
