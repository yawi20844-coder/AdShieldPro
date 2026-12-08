#!/usr/bin/env python3
"""
Verifies a Room migration against real SQLite **without** an Android SDK.

Why: a wrong migration is the worst kind of bug this app can ship. It does not fail in tests, it
fails on a user's existing install at launch, after they already have months of DNS history. Room's
schema JSON plus sqlite3 is enough to prove three things:

  1. the migration's SQL runs on a database built from the previous schema,
  2. the resulting table matches the entity declaration (types, NOT NULL, primary key, indices),
  3. existing data is still there afterwards.

Usage: tools/verification/verify_room_migration.py [from_version] [to_version]
Exit 0 = valid. Anything else = do not ship.
"""
import json
import re
import sqlite3
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCHEMA_DIR = ROOT / "app/schemas/com.adshield.pro.data.local.db.AdShieldDatabase"
DB_SRC = ROOT / "app/src/main/java/com/adshield/pro/data/local/db/AdShieldDatabase.kt"
ENTITIES = ROOT / "app/src/main/java/com/adshield/pro/data/local/db/Entities.kt"

# Table the current migration is expected to produce, described exactly as Entities.kt declares it.
EXPECTED_TABLE = {
    "name": "app_daily_stats",
    "columns": {
        "date_epoch_day": ("INTEGER", 1),
        "package_name": ("TEXT", 1),
        "app_name": ("TEXT", 1),
        "total_queries": ("INTEGER", 1),
        "blocked_queries": ("INTEGER", 1),
    },
    "primary_key": ["date_epoch_day", "package_name"],
    "indices": ["index_app_daily_stats_date_epoch_day"],
}


def load_schema(version: int) -> dict:
    path = SCHEMA_DIR / f"{version}.json"
    if not path.exists():
        sys.exit(f"FAIL: no exported schema for v{version} at {path}")
    return json.loads(path.read_text())["database"]


def build_database(schema: dict) -> sqlite3.Connection:
    db = sqlite3.connect(":memory:")
    for entity in schema["entities"]:
        db.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
        for idx in entity.get("indices", []):
            db.execute(idx["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
    return db


def migration_sql(from_version: int, to_version: int) -> list[str]:
    src = DB_SRC.read_text()
    marker = f"val MIGRATION_{from_version}_{to_version}"
    if marker not in src:
        sys.exit(f"FAIL: {marker} not found in AdShieldDatabase.kt")
    block = src[src.index(marker):]
    # Stop at the next migration declaration, if any.
    nxt = re.search(r"\n\s*val MIGRATION_\d+_\d+", block[len(marker):])
    if nxt:
        block = block[: len(marker) + nxt.start()]
    # Join Kotlin string concatenation before extracting literals.
    merged = re.sub(r'"\s*\+\s*\n?\s*"', "", block)
    return [s for s in re.findall(r'"([^"]*)"', merged) if "CREATE" in s or "ALTER" in s]


def main() -> int:
    from_version = int(sys.argv[1]) if len(sys.argv) > 1 else 2
    to_version = int(sys.argv[2]) if len(sys.argv) > 2 else 3
    problems: list[str] = []

    schema = load_schema(from_version)
    db = build_database(schema)

    # Seed a row in every table so data loss is detectable rather than assumed.
    seeded = 0
    for entity in schema["entities"]:
        cols = [c["columnName"] for c in entity["fields"]]
        placeholders = ",".join("?" for _ in cols)
        values = []
        for c in entity["fields"]:
            t = c["affinity"].lower()
            values.append(0 if "int" in t else "")
        try:
            db.execute(
                f"INSERT INTO {entity['tableName']} ({','.join(cols)}) VALUES ({placeholders})",
                values,
            )
            seeded += 1
        except sqlite3.Error:
            pass  # table may have constraints a synthetic row cannot satisfy

    for sql in migration_sql(from_version, to_version):
        try:
            db.execute(sql)
        except sqlite3.Error as exc:
            problems.append(f"migration SQL failed: {exc}\n  {sql[:120]}")

    for entity in schema["entities"]:
        count = db.execute(f"SELECT COUNT(*) FROM {entity['tableName']}").fetchone()[0]
        if count == 0:
            problems.append(f"pre-existing rows in {entity['tableName']} were lost")

    info = list(db.execute(f"PRAGMA table_info({EXPECTED_TABLE['name']})"))
    if not info:
        problems.append(f"{EXPECTED_TABLE['name']} was not created")
    else:
        actual = {r[1]: (r[2].upper(), r[3], r[5]) for r in info}
        for name, (typ, notnull) in EXPECTED_TABLE["columns"].items():
            if name not in actual:
                problems.append(f"missing column {name}")
                continue
            if actual[name][0] != typ:
                problems.append(f"{name}: type {actual[name][0]} != {typ}")
            if actual[name][1] != notnull:
                problems.append(f"{name}: NOT NULL {actual[name][1]} != {notnull}")
        pk = sorted(r[1] for r in info if r[5] > 0)
        if pk != sorted(EXPECTED_TABLE["primary_key"]):
            problems.append(f"primary key {pk} != {EXPECTED_TABLE['primary_key']}")
        indices = [r[1] for r in db.execute(f"PRAGMA index_list({EXPECTED_TABLE['name']})")]
        for idx in EXPECTED_TABLE["indices"]:
            if idx not in indices:
                problems.append(f"missing index {idx}")

    # The DAO uses OnConflictStrategy.REPLACE: prove the composite key actually makes that an upsert.
    if not problems:
        try:
            db.execute(f"INSERT OR REPLACE INTO {EXPECTED_TABLE['name']} VALUES (1,'com.a','A',10,4)")
            db.execute(f"INSERT OR REPLACE INTO {EXPECTED_TABLE['name']} VALUES (1,'com.a','A',11,5)")
            total = db.execute(
                f"SELECT total_queries FROM {EXPECTED_TABLE['name']} WHERE package_name='com.a'"
            ).fetchone()[0]
            if total != 11:
                problems.append(f"REPLACE upsert did not update, total_queries={total}")
        except sqlite3.Error as exc:
            problems.append(f"upsert check failed: {exc}")

    if problems:
        print(f"MIGRATION {from_version}->{to_version}: INVALID")
        for p in problems:
            print("  -", p)
        return 1
    print(f"MIGRATION {from_version}->{to_version}: VALID")
    print(f"  columns checked, composite key enforced, {seeded} seeded tables preserved, upsert works")
    return 0


if __name__ == "__main__":
    sys.exit(main())
