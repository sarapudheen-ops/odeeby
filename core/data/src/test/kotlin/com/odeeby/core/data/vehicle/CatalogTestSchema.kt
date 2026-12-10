package com.odeeby.core.data.vehicle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * A small stand-in for the bundled catalog.
 *
 * The real asset is 139 MB and is unpacked exactly once, by
 * [CatalogAssetTest]. Every other test gets this fixture: the same table
 * definitions and the same constraints, with a handful of rows. That keeps the
 * suite fast while still exercising real SQLite, real foreign keys and real
 * statements.
 *
 * The schema below is copied from the asset (`PRAGMA table_info`), and
 * [CatalogAssetTest] fails if the asset grows a table this file does not know
 * about, so the two cannot drift silently.
 */
object CatalogTestSchema {
    const val DATABASE_NAME = "vehicle_catalog.db"

    /** Every table the fixture creates; a subset of the asset's own list. */
    val TABLES = listOf(
        "catalog_meta",
        "brands",
        "models",
        "catalog",
        "profiles",
        "profile_aliases",
        "pids",
        "dtc_sources",
        "dtcs",
        "dtc_translations",
        "vag_micro_containers",
        "vag_micro_items",
        "vag_micro_f",
        "vag_micro_g",
        "vag_strings",
        "vag_model_codes",
        "renault_ecus",
        "embedded_dbs",
        "embedded_db_entries",
    )

    private val DDL = listOf(
        "CREATE TABLE catalog_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
        "CREATE TABLE brands (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)",
        "CREATE TABLE models (id INTEGER PRIMARY KEY, brand_id INTEGER NOT NULL REFERENCES brands(id), " +
            "name TEXT NOT NULL)",
        "CREATE TABLE catalog (model_id INTEGER NOT NULL REFERENCES models(id), alias TEXT NOT NULL, " +
            "PRIMARY KEY (model_id, alias))",
        "CREATE TABLE profiles (shard INTEGER NOT NULL, doc_key TEXT NOT NULL, pi INTEGER, " +
            "pid_count INTEGER NOT NULL, aliases_json TEXT NOT NULL, metadata_json TEXT NOT NULL, " +
            "PRIMARY KEY (shard, doc_key))",
        "CREATE TABLE profile_aliases (alias TEXT PRIMARY KEY, shard INTEGER NOT NULL, " +
            "doc_key TEXT NOT NULL, FOREIGN KEY (shard, doc_key) REFERENCES profiles(shard, doc_key))",
        "CREATE TABLE pids (shard INTEGER NOT NULL, doc_key TEXT NOT NULL, seq INTEGER NOT NULL, " +
            "pid_id INTEGER, cmd TEXT, name TEXT, short_name TEXT, header TEXT, tp INTEGER, " +
            "unit INTEGER, max REAL, min REAL, mul REAL, div REAL, ofs REAL, bcm TEXT, acm TEXT, " +
            "dl INTEGER, bit INTEGER, sbi INTEGER, fr TEXT, rl INTEGER, sig INTEGER, rbs INTEGER, " +
            "abrprole INTEGER, tvv TEXT, skip_cycles INTEGER, raw_json TEXT NOT NULL, " +
            "PRIMARY KEY (shard, doc_key, seq), " +
            "FOREIGN KEY (shard, doc_key) REFERENCES profiles(shard, doc_key))",
        "CREATE TABLE dtc_sources (id TEXT PRIMARY KEY, name TEXT NOT NULL, count INTEGER NOT NULL)",
        "CREATE TABLE dtcs (source TEXT NOT NULL, seq INTEGER NOT NULL, type INTEGER NOT NULL, " +
            "code TEXT NOT NULL, description TEXT NOT NULL, PRIMARY KEY (source, seq))",
        "CREATE TABLE dtc_translations (source TEXT NOT NULL, lang TEXT NOT NULL, " +
            "seq INTEGER NOT NULL, type INTEGER NOT NULL, code TEXT NOT NULL, " +
            "description TEXT NOT NULL, PRIMARY KEY (source, lang, seq))",
        "CREATE TABLE vag_micro_containers (id INTEGER PRIMARY KEY, flag INTEGER NOT NULL, " +
            "f_count INTEGER NOT NULL, g_count INTEGER NOT NULL, item_count INTEGER NOT NULL)",
        "CREATE TABLE vag_micro_items (container INTEGER NOT NULL, seq INTEGER NOT NULL, " +
            "code_ref_raw INTEGER NOT NULL, en_long_off INTEGER NOT NULL, ru_off INTEGER NOT NULL, " +
            "de_off INTEGER NOT NULL, en_short_off INTEGER NOT NULL, code_off INTEGER NOT NULL, " +
            "PRIMARY KEY (container, seq))",
        "CREATE TABLE vag_micro_f (container INTEGER NOT NULL, seq INTEGER NOT NULL, " +
            "offset INTEGER NOT NULL, text TEXT NOT NULL, PRIMARY KEY (container, seq))",
        "CREATE TABLE vag_micro_g (container INTEGER NOT NULL, seq INTEGER NOT NULL, " +
            "offset INTEGER NOT NULL, text TEXT NOT NULL, PRIMARY KEY (container, seq))",
        "CREATE TABLE vag_strings (offset INTEGER PRIMARY KEY, seq INTEGER NOT NULL, " +
            "text TEXT NOT NULL)",
        "CREATE TABLE vag_model_codes (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, " +
            "start_year INTEGER, end_year INTEGER, model_codes_json TEXT NOT NULL, " +
            "raw_json TEXT NOT NULL)",
        "CREATE TABLE renault_ecus (filename TEXT PRIMARY KEY, request_header TEXT, " +
            "response_header TEXT, atst TEXT, start_command TEXT, reboot_command TEXT, " +
            "ident_count INTEGER NOT NULL, idents_json TEXT NOT NULL, raw_json TEXT NOT NULL)",
        "CREATE TABLE embedded_dbs (db TEXT PRIMARY KEY, kind TEXT NOT NULL, " +
            "source_size INTEGER NOT NULL, entry_count INTEGER NOT NULL)",
        "CREATE TABLE embedded_db_entries (db TEXT NOT NULL, seq INTEGER NOT NULL, uid INTEGER, " +
            "name TEXT, description TEXT, group_id INTEGER, address TEXT, rqh TEXT, rsh TEXT, " +
            "raw_json TEXT NOT NULL, PRIMARY KEY (db, seq))",
        "CREATE INDEX idx_catalog_alias ON catalog(alias)",
        "CREATE INDEX idx_dtcs_code ON dtcs(code)",
        "CREATE INDEX idx_pids_cmd ON pids(cmd)",
        "CREATE INDEX idx_embedded_uid ON embedded_db_entries(uid)",
    )

    /** Creates an empty fixture database at the app's catalog path. */
    fun create(context: Context, name: String = DATABASE_NAME): File {
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.setForeignKeyConstraintsEnabled(true)
            DDL.forEach(database::execSQL)
        }
        return file
    }

    /** Fills [file] with a compact, realistic set of rows. */
    fun seed(file: File) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            database.setForeignKeyConstraintsEnabled(true)
            database.beginTransaction()
            seedCatalog(database)
            seedDtos(database)
            seedVag(database)
            seedReference(database)
            database.setTransactionSuccessful()
            database.endTransaction()
        }
    }

    private fun seedCatalog(database: SQLiteDatabase) {
        database.execSQL("INSERT INTO catalog_meta (key, value) VALUES ('catalog_asset_version', '7')")
        database.execSQL("INSERT INTO brands (id, name) VALUES (1, 'Acura'), (2, 'Audi'), (3, 'BMW')")
        database.execSQL(
            "INSERT INTO models (id, brand_id, name) VALUES (1, 1, 'OBD-II / EOBD'), (2, 2, 'A4'), " +
                "(3, 2, 'A6'), (4, 3, '3 Series')",
        )
        database.execSQL(
            "INSERT INTO profiles (shard, doc_key, pi, pid_count, aliases_json, metadata_json) VALUES " +
                "(0, '0', 16335000, 2, '[\"alias-a\"]', '{}'), " +
                "(0, '1', 15450000, 1, '[\"alias-b\",\"alias-c\"]', '{}'), " +
                "(2, '8', 15795000, 1, '[\"alias-d\"]', '{}')",
        )
        database.execSQL(
            "INSERT INTO profile_aliases (alias, shard, doc_key) VALUES ('alias-a', 0, '0'), " +
                "('alias-b', 0, '1'), ('alias-c', 0, '1'), ('alias-d', 2, '8')",
        )
        database.execSQL(
            "INSERT INTO catalog (model_id, alias) VALUES (1, 'alias-a'), (2, 'alias-b'), " +
                "(3, 'alias-c'), (4, 'alias-d')",
        )
        val insert = "INSERT INTO pids (shard, doc_key, seq, pid_id, cmd, name, short_name, " +
            "header, tp, unit, max, min, mul, div, ofs, bcm, acm, dl, bit, sbi, fr, rl, sig, rbs, " +
            "abrprole, tvv, skip_cycles, raw_json) VALUES " +
            "(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
        for (row in PID_ROWS) database.execSQL(insert, row)
    }

    private fun seedDtos(database: SQLiteDatabase) {
        database.execSQL(
            "INSERT INTO dtc_sources (id, name, count) VALUES ('BMW', 'BMW', 2), " +
                "('Generic', 'Generic', 1), ('VAG', 'VAG', 1)",
        )
        database.execSQL(
            "INSERT INTO dtcs (source, seq, type, code, description) VALUES " +
                "('BMW', 0, 2, 'P1121', 'Pedal position sensor 1'), " +
                "('BMW', 1, 2, 'P0301', 'Cylinder 1 misfire'), " +
                "('Generic', 0, 2, 'P0301', 'Cylinder 1 misfire detected'), " +
                "('VAG', 0, 2, 'P1501', 'Battery voltage too low')",
        )
        database.execSQL(
            "INSERT INTO dtc_translations (source, lang, seq, type, code, description) VALUES " +
                "('BMW', 'ru', 0, 2, 'P1121', 'Датчик положения педали 1'), " +
                "('BMW', 'de', 1, 2, 'P0301', 'Zylinder 1 Fehlzuendung'), " +
                "('VAG', 'ru', 0, 2, 'P1501', 'Напряжение аккумулятора слишком низкое')",
        )
    }

    private fun seedVag(database: SQLiteDatabase) {
        database.execSQL(
            "INSERT INTO vag_micro_containers (id, flag, f_count, g_count, item_count) VALUES " +
                "(0, 1, 2, 2, 3), (1, 1, 1, 0, 1)",
        )
        database.execSQL(
            "INSERT INTO vag_strings (offset, seq, text) VALUES " +
                "(0, 0, 'P140100'), (8, 1, 'P140000'), (16, 2, 'P133600'), " +
                "(100, 3, 'EGR vacuum regulator, short circuit to ground'), " +
                "(200, 4, 'Клапан рециркуляции ОГ'), " +
                "(300, 5, 'Ventil für Abgasrückführung'), " +
                "(400, 6, 'EGR vacuum regulator'), " +
                "(500, 7, 'Engine torque monitoring')",
        )
        database.execSQL(
            "INSERT INTO vag_micro_items (container, seq, code_ref_raw, en_long_off, ru_off, " +
                "de_off, en_short_off, code_off) VALUES " +
                "(0, 0, 2620, 100, 200, 300, 400, 0), " +
                "(0, 1, 2621, 500, 200, 300, 400, 8), " +
                "(0, 2, 2622, 500, 200, 300, 400, 16), " +
                "(1, 0, 9999, 100, 200, 300, 400, 500)",
        )
        database.execSQL(
            "INSERT INTO vag_micro_f (container, seq, offset, text) VALUES (0, 0, 7019427, 'AU21X'), " +
                "(0, 1, 7019433, 'AU27X'), (1, 0, 7019439, 'AU35X')",
        )
        database.execSQL(
            "INSERT INTO vag_micro_g (container, seq, offset, text) VALUES " +
                "(0, 0, 7022846, 'BV_EnginContrModul1UDS'), " +
                "(0, 1, 7022869, 'EV_ECM00BTD03004L907445A')",
        )
        database.execSQL(
            "INSERT INTO vag_model_codes (id, name, start_year, end_year, model_codes_json, raw_json) " +
                "VALUES (1, 'AU21X', 2011, 2018, '[\"8X\", \"8U\"]', " +
                "'{\"Name\":\"AU21X\",\"StartYear\":2011,\"EndYear\":2018,\"ModelCodes\":[\"8X\",\"8U\"]}'), " +
                "(2, 'AU27X', 2019, 9999, '[\"GB\"]', " +
                "'{\"Name\":\"AU27X\",\"StartYear\":2019,\"EndYear\":9999,\"ModelCodes\":[\"GB\"]}')",
        )
    }

    private fun seedReference(database: SQLiteDatabase) {
        database.execSQL(
            "INSERT INTO renault_ecus (filename, request_header, response_header, atst, " +
                "start_command, reboot_command, ident_count, idents_json, raw_json) VALUES " +
                "('ABSESC_X_ALL_1003.db', '740', '760', '64', '10C0', '', 2, " +
                "'[{\"RequestHeader\":\"740\",\"diagversion\":4,\"supplier\":\"BOSCH\"," +
                "\"version\":\"V1\",\"soft\":\"81298\",\"IsEmpty\":false}," +
                "{\"RequestHeader\":\"740\",\"diagversion\":8,\"supplier\":\"303337\"," +
                "\"version\":\"021500\",\"soft\":\"6744\",\"IsEmpty\":false}]', " +
                "'{\"Filename\":\"ABSESC_X_ALL_1003.db\",\"RequestHeader\":\"740\",\"ResponseHeader\":\"760\"}')",
        )
        database.execSQL(
            "INSERT INTO embedded_dbs (db, kind, source_size, entry_count) VALUES " +
                "('Renault.ABSESC_X_ALL_1003.db', 'bson', 8725, 2), ('mqbadaptations.db', 'json', 1200, 1)",
        )
        database.execSQL(
            "INSERT INTO embedded_db_entries (db, seq, uid, name, description, group_id, address, " +
                "rqh, rsh, raw_json) VALUES " +
                "('Renault.ABSESC_X_ALL_1003.db', 0, 10000, 'TPMS activation step 1', " +
                "'Only for ABS+ESP', 19, '224BF0', '740', '760', " +
                "'{\"UID\":10000,\"NM\":\"TPMS activation step 1\"}'), " +
                "('Renault.ABSESC_X_ALL_1003.db', 1, 10002, 'Hill start assist', " +
                "'Only for ABS+ESP', 2, '224B31', '740', '760', " +
                "'{\"UID\":10002,\"NM\":\"Hill start assist\"}'), " +
                "('mqbadaptations.db', 0, 500, 'Start/Stop disable', NULL, 3, '0600', '710', '718', " +
                "'{\"UID\":500,\"NM\":\"Start/Stop disable\"}')",
        )
    }

    /** Creates and seeds the fixture. */
    fun install(context: Context): File = create(context).also { seed(it) }

    /**
     * Fixture PIDs in column order, one array per row.
     *
     * Written as bind arguments rather than one long SQL literal so each row
     * stays readable and a wrong column count fails loudly at seed time.
     */
    private val PID_ROWS: List<Array<Any?>> = listOf(
        arrayOf(
            0, "0", 0, 16_335_000L, "220105", "[ECM] Engine oil level", null, "7E0", 1, 36,
            null, null, 0.007629, null, null, null, null, 2, null, null, null, null, null, null,
            null, null, null,
            "{\"CMD\":\"220105\",\"DL\":2,\"MUL\":0.007629,\"TP\":1,\"UN\":36,\"NM\":\"[ECM] Engine oil level\",\"~\":\"3A\"}",
        ),
        arrayOf(
            0, "0", 1, 16_335_001L, "220156", "[ECM] Engine oil temperature", null, "7E0", 1, 15,
            null, null, 0.023437, null, -273.0, null, null, 2, null, null, null, null, null, null,
            null, null, null,
            "{\"CMD\":\"220156\",\"OFS\":-273.0,\"UN\":15,\"NM\":\"[ECM] Engine oil temperature\",\"~\":\"1A\"}",
        ),
        arrayOf(
            0, "1", 0, 15_450_004L, "22E002", "[ECM] Injector pulse width 1", "IPW1", "7E0", 1, 44,
            0.0, null, 0.8192, null, null, null, null, 2, 1, 22, null, null, null, 1, null, null, null,
            "{\"CMD\":\"22E002\",\"SBI\":22,\"MUL\":0.8192,\"BIT\":1,\"RBS\":1,\"NM\":\"[ECM] Injector pulse width 1\",\"~\":\"2A\"}",
        ),
        arrayOf(
            2, "8", 0, 15_795_002L, "22031E", "[VCU] Battery SoC", null, "7E0", 1, 14,
            null, null, 1000.0, 10000.0, null, null, null, 2, null, null, null, null, null, null,
            15, null, null,
            "{\"CMD\":\"22031E\",\"MUL\":1000.0,\"DIV\":10000.0,\"ABRPRole\":15,\"NM\":\"[VCU] Battery SoC\"}",
        ),
    )
}
