"""Verify the shipped base and inventory the separate, historical reference snapshot.

Run from the repository root. Never import the reference files into the app,
rewrite the archived hashes, or use this check as evidence of licensing.
"""

import csv
from contextlib import closing
import gzip
from hashlib import sha256
from pathlib import Path
import sqlite3
import tempfile

ASSET = Path("core/data/src/main/assets/vehicle_catalog.db.gz")
REFERENCE = Path("carscanner_raw_db")
GZIP_SHA256 = "9ae56d5046704909e1709c4b2da497ba3318ad7a25c93f9f8759967788684533"
BASE_SHA256 = "fbdeb4b5ed8112d739793ee523a5995743873d1ac90d4b7459f4843f5347e2c6"
BASE_SIZE = 145_231_872
COUNTS = {
    "brands": 189, "models": 2863, "catalog": 6058, "profile_aliases": 1799,
    "profiles": 1338, "pids": 128915, "dtc_sources": 43, "dtcs": 51294,
}

# The archived list differs from the checkout for two README files, the
# manifest and a renamed .NET resource. Pin the exact checkout bytes of those
# documents, not a general permission to ignore changed documentation.
INDEX_SHA256 = "7000fa221640027c57e84174d0fbd38498e81804bcf06bef3720127c8ea32c60"
CHECKOUT_METADATA = {
    "README.txt": "94bb2bf499ed158ba33b299444c77c3434a1ef28e1666733eafc8514a6c18453",
    "manifest.csv": "1ae6079a39ef98659b88f19cf86617e961e0fb1a6d3201e0921e3ed98c375b0e",
    "active_2.2.64/README.txt": "1df79ec904c4dbbcff40cb23c3376907eb45d4563ae3dca59e6d17a82995c60a",
}
RENAME = {"misc/Resources.resources": "misc/CarScannerMaui.Resources.resources"}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(path):
    result = sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(256 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def verify_base():
    require(digest(ASSET) == GZIP_SHA256, "Compressed catalog changed")
    with tempfile.TemporaryDirectory() as tmp:
        target = Path(tmp) / "base.db"
        with gzip.open(ASSET, "rb") as source, target.open("wb") as output:
            while block := source.read(256 * 1024):
                output.write(block)
                require(output.tell() <= BASE_SIZE, "Unpacked catalog too large")
        require(target.stat().st_size == BASE_SIZE and digest(target) == BASE_SHA256, "Unpacked catalog changed")
        with closing(sqlite3.connect(f"{target.as_uri()}?mode=ro&immutable=1", uri=True)) as db:
            require(db.execute("PRAGMA user_version").fetchone() == (0,), "Unexpected catalog schema")
            require(db.execute("PRAGMA integrity_check").fetchall() == [("ok",)], "SQLite integrity failure")
            require(db.execute("PRAGMA foreign_key_check").fetchone() is None, "Foreign key violation")
            for table, count in COUNTS.items():
                require(db.execute(f"SELECT count(*) FROM {table}").fetchone() == (count,), f"Unexpected {table} count")
            for check in (
                "SELECT 1 FROM catalog LEFT JOIN profile_aliases USING(alias) WHERE shard IS NULL",
                "SELECT 1 FROM profiles WHERE shard = 90",
                "SELECT 1 FROM profiles p WHERE pid_count != (SELECT count(*) FROM pids WHERE shard=p.shard AND doc_key=p.doc_key)",
                "SELECT 1 FROM dtcs LEFT JOIN dtc_sources ON source = id WHERE id IS NULL",
                "SELECT 1 FROM dtc_sources WHERE count != (SELECT count(*) FROM dtcs WHERE source=dtc_sources.id)",
            ):
                require(db.execute(check).fetchone() is None, f"Catalog invariant failed: {check}")
    print(f"Bundled catalog: {BASE_SHA256}, {BASE_SIZE} bytes; integrity, counts, aliases and sources OK")


def verify_references():
    index = REFERENCE / "SHA256SUMS.txt"
    require(digest(index) == INDEX_SHA256, "Archived digest list changed")
    inventory = {}
    for line in index.read_text().splitlines():
        expected, name = line.split("  ", 1)
        actual = REFERENCE / RENAME.get(name, name)
        require(actual.is_file() and not actual.is_symlink(), f"Missing reference: {name}")
        checksum = digest(actual)
        require(checksum == CHECKOUT_METADATA.get(name, expected), f"Changed reference: {actual}")
        inventory[name] = (actual.stat().st_size, checksum)
    require(len(inventory) == 538, "Unexpected reference inventory")
    for folder, column, count in (("", "decrypted_path", 518), ("active_2.2.64", "file", 16)):
        with (REFERENCE / folder / "manifest.csv").open(encoding="utf-8-sig", newline="") as file:
            entries = list(csv.DictReader(file))
        require(len(entries) == len({row[column] for row in entries}) == count, f"Unexpected entries in {folder}/manifest.csv")
        for row in entries:
            name = (Path(folder) / row[column]).as_posix()
            require(inventory.get(name) == (int(row["size"]), row["sha256"]), f"Stale manifest entry: {name}")
    print("Reference inventory: 518 embedded and 16 active entries; 3 checkout metadata digests and 1 path alias applied")


if __name__ == "__main__":
    verify_base()
    verify_references()
