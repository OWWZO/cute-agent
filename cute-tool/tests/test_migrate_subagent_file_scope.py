import hashlib
import sqlite3
from pathlib import Path

from scripts.migrate_subagent_file_scope import main


def _file_id(request_id: str, filename: str) -> str:
    return hashlib.md5((request_id + filename).encode("utf-8")).hexdigest()


def _create_db(path: Path, rows: list[tuple]) -> None:
    connection = sqlite3.connect(path)
    connection.execute(
        """
        CREATE TABLE fileinfo (
            id INTEGER PRIMARY KEY,
            file_id TEXT UNIQUE,
            filename TEXT NOT NULL,
            file_path TEXT NOT NULL,
            description TEXT,
            file_size INTEGER,
            status INTEGER NOT NULL,
            request_id TEXT,
            create_time TEXT
        )
        """
    )
    connection.executemany(
        "INSERT INTO fileinfo VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", rows
    )
    connection.commit()
    connection.close()


def _rows(path: Path) -> list[tuple]:
    connection = sqlite3.connect(path)
    try:
        return connection.execute(
            "SELECT id, file_id, filename, file_path, status, request_id "
            "FROM fileinfo ORDER BY id"
        ).fetchall()
    finally:
        connection.close()


def test_apply_merges_conflict_and_removes_source_record(tmp_path, monkeypatch, capsys):
    database = tmp_path / "files.db"
    source_file = tmp_path / "skilloutput" / "root-session" / "report.txt"
    source_file.parent.mkdir(parents=True)
    source_file.write_text("report", encoding="utf-8")
    target_id = _file_id("root-session", "report.txt")
    _create_db(
        database,
        [
            (1, "source-id", "report.txt", str(source_file), "", 6, 1, "sub_child", None),
            (2, target_id, "report.txt", str(source_file), "", 6, 0, "root-session", None),
        ],
    )
    monkeypatch.setattr("sys.argv", ["migrate", "--db", str(database), "--apply"])

    main()

    assert _rows(database) == [(1, "source-id", "report.txt", str(source_file), 0, "sub_child"),
                               (2, target_id, "report.txt", str(source_file), 1, "root-session")]
    assert "migratable=1" in capsys.readouterr().out


def test_apply_is_idempotent_after_source_is_retired(tmp_path, monkeypatch, capsys):
    database = tmp_path / "files.db"
    source_file = tmp_path / "skilloutput" / "root-session" / "report.txt"
    source_file.parent.mkdir(parents=True)
    source_file.write_text("report", encoding="utf-8")
    _create_db(
        database,
        [(1, "source-id", "report.txt", str(source_file), "", 6, 1, "sub_child", None)],
    )
    monkeypatch.setattr("sys.argv", ["migrate", "--db", str(database), "--apply"])

    main()
    first = _rows(database)
    capsys.readouterr()
    main()
    second = _rows(database)

    assert second == first
    assert first[0][1] == _file_id("root-session", "report.txt")
    assert first[0][5] == "root-session"
    assert "migratable=0" in capsys.readouterr().out


def test_apply_reports_different_content_without_overwriting(tmp_path, monkeypatch, capsys):
    database = tmp_path / "files.db"
    source_file = tmp_path / "skilloutput" / "root-session" / "report.txt"
    target_file = tmp_path / "existing-report.txt"
    source_file.parent.mkdir(parents=True)
    source_file.write_text("source", encoding="utf-8")
    target_file.write_text("target", encoding="utf-8")
    target_id = _file_id("root-session", "report.txt")
    _create_db(
        database,
        [
            (1, "source-id", "report.txt", str(source_file), "", 6, 1, "sub_child", None),
            (2, target_id, "report.txt", str(target_file), "", 6, 1, "root-session", None),
        ],
    )
    monkeypatch.setattr("sys.argv", ["migrate", "--db", str(database), "--apply"])

    main()

    assert _rows(database) == [(1, "source-id", "report.txt", str(source_file), 1, "sub_child"),
                               (2, target_id, "report.txt", str(target_file), 1, "root-session")]
    assert target_file.read_text(encoding="utf-8") == "target"
    assert "source_and_target_differ" in capsys.readouterr().out
