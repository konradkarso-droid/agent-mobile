"""Журнал между разными процессами JVM. Отказ не оставляет половину пакета."""
from pathlib import Path
import subprocess
import sys
import tempfile


def check(jar, path):
    key = ["автор", "диалог", "тема"]

    def run(*rows, ok=True):
        data = "".join("\t".join([name, *key, *map(str, fields)]) + "\n" for name, *fields in rows)
        result = subprocess.run(["java", "-Xmx480m", "-jar", str(jar), "--lessons", str(path)],
                                input=data, capture_output=True, encoding="utf-8", timeout=90)
        if ok:
            assert result.returncode == 0, result.stderr
        else:
            assert result.returncode == 2 and not result.stdout
        return result.stdout

    def control(n, who, period):
        return ["verify", n, 2, n, "автор", "утро", "отчёт", "true", who, period, "отчёт", "false"]

    status = ["status", 2]
    question = ["hear", 5, 2, 5, "Это были разные люди."]
    first = run(["watch", 1, 2, "11", "-", "Текст один", "Текст два"],
                ["hear", 3, 2, 3, "Это было в разное время."], control(4, "автор", "вечер"))
    assert "FALSE_ALARM" in first and "PERIOD" in first
    saved = path.read_bytes()
    run(question, control(5, "коллега", "утро"), ok=False)
    assert path.read_bytes() == saved
    assert "SUSPENDED" in run(question)
    assert "REPLACED" in run(control(6, "коллега", "утро"))
    result = run(status)
    assert "было [PERIOD]" in result and "подтверждено [PERSON]" in result
    broken = path.read_bytes()[:-1]
    path.write_bytes(broken)
    run(status, ok=False)
    assert path.read_bytes() == broken


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        check(Path(sys.argv[1]).resolve(), Path(directory) / "lessons.bin")
    print("Сохранение, пересмотр, обрыв пакета и повреждённый файл проверены.")
