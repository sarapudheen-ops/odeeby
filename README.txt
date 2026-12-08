Car Scanner ELM OBD2 - raw decrypted resource tree
=================================================
Source app : extracted vehicle profile database
Created    : 2026-12-08 07:27:46

This folder is the raw, one-file-per-resource counterpart to the parsed
export in ../export/. Files here are the exact decrypted/decompressed
bytes; nothing is re-serialized.

Layout
------
profiles/            decrypted profile catalog JSON and 4 BSON shards
bson_db/             82 encrypted databases, raw decrypted BSON
json_db/             6 plain JSON databases (renamed .json, bytes unchanged, may have UTF-8 BOM)
dtc_db/              43 binary DTC databases (custom length-prefixed format)
dtc_translations/    13 localized DTC databases (ru/tr/de)
vag/                 raw decrypted VAG micro database and string table
vag_datasets/        363 plaintext VAG coding/measurement datasets
json_datasets/       2 MQB light-function/type JSON datasets
misc/                .NET UI resources and the Ptiny blob (not vehicle data)
manifest.csv         original resource -> decrypted file, size, sha256, parsed path

Counts
------
resources             518 / 518
bson databases        82
json databases        6
dtc databases         43
dtc translations      13
vag micro files       1
vag string files      1
vag datasets          363
json datasets         2
misc files            2
total bytes           79227907

Formats
-------
- Profiles and bson_db files are BSON documents. The top-level document is
  keyed "0".."N"; use tools/cs_bson.py or any BSON parser.
- dtc_db and dtc_translations files use the app's custom binary format:
  u32 total size, then repeated [u8 type][NUL-terminated code]
  [u32 description length including NUL][UTF-8 description].
- json_db and json_datasets files are plain JSON; some retain a UTF-8 BOM.
- vag/vag.micro.vag.dec.bin is a container tree:
  u24 count, then per container [u8 flag][u24 fCount][fCount*3 offsets]
  [u24 gCount][gCount*3 offsets][u24 itemCount][itemCount*18 bytes].
  vag/vag.strings.vag.dec.bin is a 7-bit length-prefixed UTF-8 string stream.
- vag_datasets are the app's plaintext coding/measurement payloads,
  preserved byte-for-byte.

Note: in the VAG micro item rows, the first 3-byte value is an encoded
code-reference field (sometimes a composite \x07-separated code list);
the other five values are plain offsets into the string table. The parsed
export resolves the readable code and EN/RU/DE descriptions.


Active downloaded profile pack
------------------------------
active_2.2.64/ contains the newer app-selected 2.2.64 profile catalog and
shards, decoded from the downloaded encrypted binary diffs and fully
CRC/length validated. The profiles/ directory remains the embedded 2.2.53
baseline. Use active_2.2.64/ for the current vehicle/profile database;
all non-profile resources in this tree are unchanged.

Parsed equivalents
------------------
See ../export/ for the active-pack SQLite, CSV and JSON representations;
../export_2.2.53/ preserves the embedded-only parsed export.
  carscanner_vehicles.db
  vag_micro_items.csv.gz
  dtcdb_all.csv
  dtc_translations.csv
  embedded_db/bson/*.json
