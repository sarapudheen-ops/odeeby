Active Car Scanner profile pack 2.2.64
=============================================

Source: downloaded active profile pack
App: vehicle profile database pack
Created: 2026-12-08 16:28:02

The embedded 2.2.53 files are still in ../profiles/. This directory
contains the newer active pack that the app selects after checking
active.txt and the embedded fingerprint.

Decode algorithm:

1. profiles_cat: LZMA-alone -> JSON (411,185 bytes).
2. profiles_db_N: decrypt diff with libvndctx.so n7q3v1 variant 3,
   mode 0, absolute position 0, both native seeds zero.
   Key = big-endian CRC32 of the embedded compressed base shard.
3. Read 4-byte expected CRC + little-endian Int64 rebuilt size,
   copy min(size, base length) base bytes, then apply absolute-offset
   patch commands (UInt32 offset, UInt32 length, bytes).
4. Verify rebuilt length and CRC32; rebuilt shard is LZMA-alone.
5. LZMA-decompress and decrypt with variant 2, mode 0, zero seed.

Shard verification:

  shard 0: base_crc=132D73E9 diff_header_crc=78C80069 rebuilt=2264151 BSON=12251532 verified=True
  shard 1: base_crc=B9B50422 diff_header_crc=4FB50413 rebuilt=2257401 BSON=12251468 verified=True
  shard 2: base_crc=E4E92E57 diff_header_crc=578AC411 rebuilt=2238058 BSON=12251466 verified=True
  shard 3: base_crc=99D597BB diff_header_crc=ABC979E1 rebuilt=2245659 BSON=12251523 verified=True

Active counts: 189 brands, 2,863 models, 6,058 catalog rows,
1,338 profiles, 1,799 aliases, 128,915 PIDs.
Embedded counts: 189 brands, 2,852 models, 6,039 catalog rows,
1,333 profiles, 1,794 aliases, 128,446 PIDs.
Every active catalog alias resolves to a profile; no orphan shard aliases.
