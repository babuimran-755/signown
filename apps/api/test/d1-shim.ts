import { readdirSync, readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { fileURLToPath } from "node:url";

const __dirname = dirname(fileURLToPath(import.meta.url));
const MIGRATIONS_DIR = join(__dirname, "../migrations");
const MIGRATION_SQL = readdirSync(MIGRATIONS_DIR)
  .filter((f) => f.endsWith(".sql"))
  .sort()
  .map((f) => readFileSync(join(MIGRATIONS_DIR, f), "utf8"))
  .join("\n");

/** Minimal in-memory D1 adapter backed by real SQLite + our actual migrations. */
export function createTestD1(): D1Database {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec(MIGRATION_SQL);

  const normalizeArgs = (args: unknown[]) =>
    args.map((v) => (v === undefined ? null : (v as string | number | null | Uint8Array)));

  // D1 supports ?1, ?2 positional params; SQLite supports them natively.
  const makePrepared = (sql: string, bound: unknown[] = []) => {
    const stmtObj = {
      bind(...params: unknown[]) {
        return makePrepared(sql, normalizeArgs(params));
      },
      async first<T = unknown>() {
        const row = sqlite.prepare(sql).get(...bound) as T | undefined;
        return row ?? null;
      },
      async all<T = unknown>() {
        const results = sqlite.prepare(sql).all(...bound) as T[];
        return { results, success: true, meta: {} };
      },
      async run() {
        const info = sqlite.prepare(sql).run(...bound);
        return { success: true, meta: { changes: info.changes } };
      },
      _execSync() {
        sqlite.prepare(sql).run(...bound);
      },
    };
    return stmtObj;
  };

  return {
    prepare(sql: string) {
      return makePrepared(sql) as unknown as D1PreparedStatement;
    },
    async batch(statements: D1PreparedStatement[]) {
      sqlite.exec("BEGIN");
      try {
        const out = [];
        for (const s of statements) {
          (s as unknown as { _execSync: () => void })._execSync();
          out.push({ success: true, results: [], meta: {} });
        }
        sqlite.exec("COMMIT");
        return out as unknown as D1Result[];
      } catch (err) {
        sqlite.exec("ROLLBACK");
        throw err;
      }
    },
  } as unknown as D1Database;
}
