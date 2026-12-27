"""Compare the bundled vehicle catalog with the raw Car Scanner 2.2.64 pack.

Compares every record, not a sample:
  brands, models, model-to-profile links (catalog), profile aliases, profiles
  (pi, pid_count, aliases, metadata), every PID field plus the raw PID JSON,
  DTC sources, DTC codes with descriptions, and the localized DTC translations.

The raw side is parsed straight from the archived resource tree
(carscanner_raw_db/active_2.2.64 for the profile pack, carscanner_raw_db for
the DTC databases), so the check stays independent of how the bundled
database was first produced.

Run from the repository root:
    python3 tools/compare_catalog.py [options]

Exit status 0 means the bundled catalog matches the raw pack exactly.
The script never writes to the catalog, the raw tree, or anything else.
"""

from __future__ import annotations

import argparse
import gzip
import json
import sqlite3
import struct
import sys
import tempfile
from collections import Counter
from pathlib import Path

DEFAULT_CATALOG = Path("core/data/src/main/assets/vehicle_catalog.db.gz")
DEFAULT_RAW_ROOT = Path("carscanner_raw_db")

# Profiles whose rows the app must not lose: shard docs are keyed "0".."N".
# Profile metadata keys live in the profile document next to "a" (aliases),
# "p" (versioned PID list) and "pi" (profile id).
PROFILE_RESERVED_KEYS = ("a", "p", "pi")

PID_COLUMNS = {
    "Id": "pid_id", "CMD": "cmd", "NM": "name", "SNM": "short_name",
    "HDR": "header", "TP": "tp", "UN": "unit", "MAX": "max", "MIN": "min",
    "MUL": "mul", "DIV": "div", "OFS": "ofs", "BCM": "bcm", "ACM": "acm",
    "DL": "dl", "BIT": "bit", "SBI": "sbi", "FR": "fr", "RL": "rl",
    "SIG": "sig", "RBS": "rbs", "ABRPRole": "abrprole", "TVV": "tvv",
    "SkipCycles": "skip_cycles",
}


class Diff:
    """Collects and reports differences for one compared entity."""

    def __init__(self, name: str, limit: int):
        self.name = name
        self.limit = limit
        self.total = 0
        self.raw_count = 0
        self.db_count = 0
        self.samples: list[str] = []

    def add(self, message: str) -> None:
        self.total += 1
        if len(self.samples) < self.limit:
            self.samples.append(message)

    def __str__(self) -> str:
        head = f"{self.name}: raw {self.raw_count}, catalog {self.db_count}"
        if not self.total:
            return f"OK    {head}"
        detail = "".join(f"\n        {line}" for line in self.samples)
        more = f"\n        ... and {self.total - len(self.samples)} more" if self.total > len(self.samples) else ""
        return f"FAIL  {head}, {self.total} differences{detail}{more}"


# ---------------------------------------------------------------------------
# Raw file parsers


def parse_bson(data: bytes, offset: int = 0):
    """Decode one BSON document. Returns (dict, offset after the document)."""
    end = offset + struct.unpack_from("<i", data, offset)[0] - 1
    offset += 4
    out: dict = {}
    while offset < end:
        kind = data[offset]
        offset += 1
        nul = data.index(b"\x00", offset)
        name = data[offset:nul].decode("utf-8")
        offset = nul + 1
        if kind == 0x01:  # double
            value: object = struct.unpack_from("<d", data, offset)[0]
            offset += 8
        elif kind == 0x02:  # string
            size = struct.unpack_from("<i", data, offset)[0]
            value = data[offset + 4:offset + 4 + size - 1].decode("utf-8")
            offset += 4 + size
        elif kind in (0x03, 0x04):  # document / array
            value, offset = parse_bson(data, offset)
        elif kind == 0x05:  # binary
            size, _subtype = struct.unpack_from("<iB", data, offset)
            value = data[offset + 5:offset + 5 + size]
            offset += 5 + size
        elif kind == 0x07:  # ObjectId
            value = data[offset:offset + 12].hex()
            offset += 12
        elif kind == 0x08:  # boolean
            value = bool(data[offset])
            offset += 1
        elif kind in (0x09, 0x0B, 0x11):  # datetime, regex (2 ints), timestamp
            value = struct.unpack_from("<q", data, offset)[0]
            offset += 8
        elif kind == 0x0A:  # null
            value = None
        elif kind == 0x10:  # int32
            value = struct.unpack_from("<i", data, offset)[0]
            offset += 4
        elif kind == 0x12:  # int64
            value = struct.unpack_from("<q", data, offset)[0]
            offset += 8
        else:
            raise ValueError(f"unsupported BSON type {kind:#04x} at byte {offset - 1}")
        out[name] = value
    if offset != end:
        raise ValueError(f"BSON document length mismatch at byte {offset}")
    return out, end + 1


def parse_profile_catalog(path: Path) -> dict:
    """profiles_cat.json: {"v": 8, "sc": shards, "b": [{n, m: [{n, a, s, d}]}]}."""
    return json.loads(path.read_text(encoding="utf-8-sig"))


def parse_dtc_database(path: Path) -> list[tuple[int, str, str]]:
    """dtc_db format: u32 file size, then records [u8 type][NUL-terminated
    code][u32 description length including NUL][UTF-8 description], ending
    with a single 0x00 terminator byte."""
    data = path.read_bytes()
    declared = struct.unpack_from("<I", data, 0)[0]
    if declared != len(data):
        raise ValueError(f"{path.name}: declared size {declared} != file size {len(data)}")
    entries: list[tuple[int, str, str]] = []
    offset = 4
    while offset < len(data):
        if data[offset] == 0:
            if offset != len(data) - 1:
                raise ValueError(f"{path.name}: terminator at {offset} is not the last byte")
            break
        kind = data[offset]
        offset += 1
        nul = data.index(b"\x00", offset)
        code = data[offset:nul].decode("utf-8")
        offset = nul + 1
        size = struct.unpack_from("<I", data, offset)[0]
        offset += 4
        description = data[offset:offset + size - 1].decode("utf-8")
        offset += size
        entries.append((kind, code, description))
    return entries


# ---------------------------------------------------------------------------
# Raw side builders


def iter_raw_pids(profile: dict):
    """Yield the PID dicts of a profile document, decoded from its versioned list."""
    raw_list = profile.get("p")
    if raw_list is None:
        return
    prefix, _, payload = raw_list.partition(":")
    if prefix not in ("v8", "v7", "v6", "v5", "v4", "v3", "v2", "v1"):
        payload = raw_list
    yield from json.loads(payload)


def raw_alias_rows(shards: list[dict]) -> set[tuple[str, int, str]]:
    """(alias, shard, doc_key) for every alias of every profile document."""
    rows: set[tuple[str, int, str]] = set()
    for shard_index, document in enumerate(shards):
        for doc_key, profile in document.items():
            for alias in profile.get("a", {}).values():
                rows.add((alias, shard_index, doc_key))
    return rows


# ---------------------------------------------------------------------------
# Comparison


class CatalogComparison:
    def __init__(self, catalog: sqlite3.Connection, raw_root: Path, limit: int):
        self.db = catalog
        self.raw_root = raw_root
        self.active = raw_root / "active_2.2.64"
        self.limit = limit
        self.diffs: list[Diff] = []

    def diff(self, name: str) -> Diff:
        item = Diff(name, self.limit)
        self.diffs.append(item)
        return item

    def query(self, sql: str, params=()):
        return self.db.execute(sql, params).fetchall()

    # -- flat tables --------------------------------------------------------

    def compare_brands(self, raw: dict) -> None:
        d = self.diff("brands")
        d.raw_count = len(raw["b"])
        rows = self.query("SELECT id, name FROM brands ORDER BY id")
        d.db_count = len(rows)
        for index, brand in enumerate(raw["b"]):
            if index >= len(rows):
                d.add(f"missing brand id {index} ({brand['n']!r})")
                continue
            if rows[index] != (index, brand["n"]):
                d.add(f"id {index}: catalog {rows[index]!r} != raw ({index}, {brand['n']!r})")
        for extra in rows[len(raw["b"]):]:
            d.add(f"brand {extra!r} not in raw pack")

    def compare_models(self, raw: dict) -> None:
        d = self.diff("models")
        raw_models = [(b, m) for b, brand in enumerate(raw["b"]) for m in brand["m"]]
        d.raw_count = len(raw_models)
        rows = self.query("SELECT id, brand_id, name FROM models ORDER BY id")
        d.db_count = len(rows)
        for expected_id, (brand_id, model) in enumerate(raw_models, start=1):
            if expected_id > len(rows):
                d.add(f"missing model id {expected_id} ({model['n']!r})")
                continue
            row = rows[expected_id - 1]
            if row != (expected_id, brand_id, model["n"]):
                d.add(f"id {expected_id}: catalog {row!r} != raw ({expected_id}, {brand_id}, {model['n']!r})")
        for extra in rows[len(raw_models):]:
            d.add(f"model {extra!r} not in raw pack")

    def compare_catalog_links(self, raw: dict) -> None:
        d = self.diff("catalog links (model -> alias)")
        raw_models = [(b, m) for b, brand in enumerate(raw["b"]) for m in brand["m"]]
        links: list[tuple[int, str]] = []
        for expected_id, (_, model) in enumerate(raw_models, start=1):
            for alias in model.get("a", []):
                links.append((expected_id, alias))
        d.raw_count = len(links)
        rows = self.query("SELECT model_id, alias FROM catalog")
        d.db_count = len(rows)
        for missing in Counter(links) - Counter(rows):
            d.add(f"missing link {missing!r}")
        for extra in Counter(rows) - Counter(links):
            d.add(f"extra link {extra!r}")

    def compare_profile_aliases(self, shards: list[dict]) -> None:
        d = self.diff("profile aliases (alias -> shard, doc_key)")
        expected = raw_alias_rows(shards)
        d.raw_count = len(expected)
        rows = {(alias, shard, doc_key) for alias, shard, doc_key in
                self.query("SELECT alias, shard, doc_key FROM profile_aliases")}
        d.db_count = len(rows)
        for alias, shard, doc_key in sorted(expected - rows):
            d.add(f"missing alias {alias!r} -> ({shard}, {doc_key!r})")
        for alias, shard, doc_key in sorted(rows - expected):
            d.add(f"extra alias {alias!r} -> ({shard}, {doc_key!r})")

    # -- profiles and PIDs ---------------------------------------------------

    def compare_profiles_and_pids(self, shards: list[dict]) -> None:
        profiles = self.diff("profiles")
        pids = self.diff("pids")
        seen_profiles: set[tuple[int, str]] = set()
        stored_profiles = {(shard, doc_key) for shard, doc_key in
                           self.query("SELECT shard, doc_key FROM profiles")}
        profiles.raw_count = sum(len(document) for document in shards)
        profiles.db_count = len(stored_profiles)
        for shard_index, document in enumerate(shards):
            for doc_key, profile in document.items():
                seen_profiles.add((shard_index, doc_key))
                row = self.query(
                    "SELECT pi, pid_count, aliases_json, metadata_json FROM profiles "
                    "WHERE shard = ? AND doc_key = ?", (shard_index, doc_key))
                if not row:
                    profiles.add(f"missing profile ({shard_index}, {doc_key!r})")
                    continue
                pi, pid_count, aliases_json, metadata_json = row[0]

                raw_aliases = list(profile.get("a", {}).values())
                if pi != profile.get("pi"):
                    profiles.add(f"({shard_index}, {doc_key!r}): pi {pi!r} != raw {profile.get('pi')!r}")
                if pid_count != len(list(iter_raw_pids(profile))):
                    profiles.add(f"({shard_index}, {doc_key!r}): pid_count {pid_count} != raw")
                if json.loads(aliases_json) != raw_aliases:
                    profiles.add(f"({shard_index}, {doc_key!r}): aliases {aliases_json!r} != raw {raw_aliases!r}")
                raw_metadata = {k: v for k, v in profile.items() if k not in PROFILE_RESERVED_KEYS}
                if json.loads(metadata_json) != raw_metadata:
                    profiles.add(f"({shard_index}, {doc_key!r}): metadata differs from raw")

                self.compare_profile_pids(pids, shard_index, doc_key, profile)
        for extra in sorted(stored_profiles - seen_profiles):
            profiles.add(f"profile {extra!r} not in raw pack")

    def compare_profile_pids(self, d: Diff, shard_index: int, doc_key: str, profile: dict) -> None:
        raw_pids = list(iter_raw_pids(profile))
        rows = self.query(
            "SELECT seq, pid_id, cmd, name, short_name, header, tp, unit, max, min, mul, div, "
            "ofs, bcm, acm, dl, bit, sbi, fr, rl, sig, rbs, abrprole, tvv, skip_cycles, raw_json "
            "FROM pids WHERE shard = ? AND doc_key = ? ORDER BY seq", (shard_index, doc_key))
        d.raw_count += len(raw_pids)
        d.db_count += len(rows)
        if len(rows) != len(raw_pids):
            d.add(f"({shard_index}, {doc_key!r}): catalog has {len(rows)} pids, raw has {len(raw_pids)}")
        for seq, (raw_pid, row) in enumerate(zip(raw_pids, rows)):
            where = f"({shard_index}, {doc_key!r}, seq {seq})"
            if row[0] != seq:
                d.add(f"{where}: seq out of order: {row[0]}")
                continue
            stored = dict(zip(
                ("pid_id", "cmd", "name", "short_name", "header", "tp", "unit", "max", "min",
                 "mul", "div", "ofs", "bcm", "acm", "dl", "bit", "sbi", "fr", "rl", "sig",
                 "rbs", "abrprole", "tvv", "skip_cycles", "raw_json"), row[1:]))
            for raw_key, column in PID_COLUMNS.items():
                raw_value = raw_pid.get(raw_key)
                if stored[column] != raw_value:
                    d.add(f"{where} {column}: catalog {stored[column]!r} != raw {raw_value!r}")
            if json.loads(stored["raw_json"]) != raw_pid:
                d.add(f"{where}: raw_json differs from the raw PID document")

    # -- DTCs ----------------------------------------------------------------

    def compare_dtcs(self) -> None:
        d = self.diff("dtc sources")
        files = sorted((self.raw_root / "dtc_db").glob("dtcdb.*.db"))
        raw_sources = {path.name[len("dtcdb."):-3] for path in files}
        d.raw_count = len(raw_sources)
        sources = self.query("SELECT id, name, count FROM dtc_sources ORDER BY id")
        d.db_count = len(sources)
        for _, name, count in sources:
            path = self.raw_root / "dtc_db" / f"dtcdb.{name}.db"
            if not path.is_file():
                d.add(f"source {name!r} has no raw dtc_db file")
                continue
            entries = parse_dtc_database(path)
            if count != len(entries):
                d.add(f"source {name!r}: catalog count {count} != raw {len(entries)}")
            self.compare_source_dtcs(name, entries)
        for extra in sorted(raw_sources - {name for _, name, _ in sources}):
            d.add(f"dtc source {extra!r} not in the catalog")

    def compare_source_dtcs(self, source: str, entries: list[tuple[int, str, str]]) -> None:
        d = self.diff(f"dtcs of {source}")
        rows = self.query(
            "SELECT seq, type, code, description FROM dtcs WHERE source = ? ORDER BY seq", (source,))
        d.raw_count = len(entries)
        d.db_count = len(rows)
        for seq, raw_row in enumerate(entries):
            if seq >= len(rows):
                d.add(f"missing dtc seq {seq}: {raw_row!r}")
                continue
            if rows[seq] != (seq, *raw_row):
                d.add(f"seq {seq}: catalog {rows[seq]!r} != raw {raw_row!r}")
        for extra in rows[len(entries):]:
            d.add(f"extra dtc row {extra!r}")

    def compare_dtc_translations(self) -> None:
        d = self.diff("dtc translations")
        files = sorted((self.raw_root / "dtc_translations").glob("dtcdb.*.db.*"))
        d.raw_count = len(files)
        rows = self.query("SELECT source, lang, seq, type, code, description FROM dtc_translations")
        d.db_count = len(rows)
        by_key: dict[tuple[str, str], list] = {}
        for source, lang, seq, kind, code, description in rows:
            by_key.setdefault((source, lang), []).append((seq, kind, code, description))
        expected_keys = set()
        for path in files:
            stem, _, lang = path.name[len("dtcdb."):].rpartition(".")
            if not stem.endswith(".db"):
                raise ValueError(f"unexpected translation file name: {path.name}")
            source = stem[:-3]
            entries = parse_dtc_database(path)
            expected_keys.add((source, lang))
            stored = by_key.get((source, lang))
            if stored is None:
                d.add(f"missing translation set ({source!r}, {lang!r})")
                continue
            if len(stored) != len(entries):
                d.add(f"({source!r}, {lang!r}): catalog has {len(stored)} rows, raw has {len(entries)}")
            for seq, raw_row in enumerate(entries):
                if seq >= len(stored):
                    d.add(f"({source!r}, {lang!r}) missing seq {seq}: {raw_row!r}")
                elif stored[seq] != (seq, *raw_row):
                    d.add(f"({source!r}, {lang!r}) seq {seq}: catalog {stored[seq]!r} != raw {raw_row!r}")
        for extra in sorted(set(by_key) - expected_keys):
            d.add(f"translation set {extra!r} has no raw file")

    def run(self, shards: list[dict], raw: dict) -> None:
        self.compare_brands(raw)
        self.compare_models(raw)
        self.compare_catalog_links(raw)
        self.compare_profile_aliases(shards)
        self.compare_profiles_and_pids(shards)
        self.compare_dtcs()
        self.compare_dtc_translations()


# ---------------------------------------------------------------------------


def load_shards(active: Path) -> list[dict]:
    shard_count = None
    shards: list[dict] = []
    for index in range(4):
        data = (active / f"profiles_db_{index}.bson").read_bytes()
        document, _ = parse_bson(data)
        shards.append(document)
        if shard_count is None:
            shard_count = len(document)
    return shards


def open_catalog(path: Path) -> sqlite3.Connection:
    with tempfile.TemporaryDirectory() as tmp:
        target = Path(tmp) / "catalog.db"
        with gzip.open(path, "rb") as source, target.open("wb") as output:
            while block := source.read(256 * 1024):
                output.write(block)
        connection = sqlite3.connect(f"{target.as_uri()}?mode=ro&immutable=1", uri=True)
        try:
            yield connection
        finally:
            connection.close()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--catalog", type=Path, default=DEFAULT_CATALOG,
                        help="path to the bundled vehicle_catalog.db.gz")
    parser.add_argument("--raw", type=Path, default=DEFAULT_RAW_ROOT,
                        help="path to the carscanner_raw_db resource tree")
    parser.add_argument("--max-report", type=int, default=10,
                        help="differences printed per entity (all are counted)")
    args = parser.parse_args()

    active = args.raw / "active_2.2.64"
    raw = parse_profile_catalog(active / "profiles_cat.json")
    shards = load_shards(active)

    catalog_gen = open_catalog(args.catalog)
    catalog = next(catalog_gen)
    comparison = CatalogComparison(catalog, args.raw, args.max_report)
    comparison.run(shards, raw)

    total = 0
    for item in comparison.diffs:
        print(item)
        total += item.total
    print(f"{'FAIL' if total else 'OK'}: {total} differences in total")
    return 1 if total else 0


if __name__ == "__main__":
    sys.exit(main())
