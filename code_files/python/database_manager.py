"""
Lightweight SQLite ORM-style database manager.
Supports table creation, CRUD, transactions, migrations, and query building.

=== KNOWN BUGS (for AI debugging practice) ===
BUG #1 [QueryBuilder.build | line ~85-88]:
    OFFSET clause is appended before LIMIT in the generated SQL string.
    Standard SQL requires LIMIT before OFFSET; SQLite raises OperationalError
    for queries using both clauses with pagination.
    INTER-CONNECTED → rest_client.py BUG #1: The REST client's LRUCache eviction
    silently corrupts the order list, so paginated API responses cached from
    database-backed endpoints will be served in wrong order.

BUG #2 [DatabaseManager.delete | line ~195]:
    `params` (a tuple of WHERE-clause values) is wrapped in an extra tuple:
    `self.execute(sql, (params,))` instead of `self.execute(sql, params)`.
    SQLite receives a nested tuple as a single binding value, causing
    "Binding 1 has no name" or wrong-type errors at runtime.
"""

import sqlite3
import logging
from contextlib import contextmanager
from dataclasses import dataclass, fields as dataclass_fields
from datetime import datetime
from typing import Any, Generator, Optional, Type, TypeVar

logger = logging.getLogger(__name__)

T = TypeVar("T")


# ---------------------------------------------------------------------------
# Type mapping
# ---------------------------------------------------------------------------

PY_TO_SQL: dict[type, str] = {
    int: "INTEGER",
    float: "REAL",
    str: "TEXT",
    bool: "INTEGER",
    bytes: "BLOB",
    datetime: "TEXT",
}


def py_to_sql_type(py_type: type) -> str:
    origin = getattr(py_type, "__origin__", None)
    if origin is type(None):
        return "TEXT"
    args = getattr(py_type, "__args__", ())
    for arg in args:
        if arg is not type(None) and arg in PY_TO_SQL:
            return PY_TO_SQL[arg]
    return PY_TO_SQL.get(py_type, "TEXT")


# ---------------------------------------------------------------------------
# Query builder
# ---------------------------------------------------------------------------

class QueryBuilder:
    def __init__(self, table: str) -> None:
        self._table = table
        self._conditions: list[str] = []
        self._params: list[Any] = []
        self._order: Optional[str] = None
        self._limit: Optional[int] = None
        self._offset: Optional[int] = None
        self._columns: list[str] = ["*"]

    def select(self, *columns: str) -> "QueryBuilder":
        self._columns = list(columns)
        return self

    def where(self, condition: str, *params: Any) -> "QueryBuilder":
        self._conditions.append(condition)
        self._params.extend(params)
        return self

    def order_by(self, column: str, desc: bool = False) -> "QueryBuilder":
        self._order = f"{column} {'DESC' if desc else 'ASC'}"
        return self

    def limit(self, n: int) -> "QueryBuilder":
        self._limit = n
        return self

    def offset(self, n: int) -> "QueryBuilder":
        self._offset = n
        return self

    def build(self) -> tuple[str, list[Any]]:
        cols = ", ".join(self._columns)
        sql = f"SELECT {cols} FROM {self._table}"
        if self._conditions:
            sql += " WHERE " + " AND ".join(self._conditions)
        if self._order:
            sql += f" ORDER BY {self._order}"
        if self._offset is not None:
            sql += f" OFFSET {self._offset}"  # BUG #1: OFFSET must come after LIMIT in SQL; SQLite raises OperationalError for paginated queries
        if self._limit is not None:
            sql += f" LIMIT {self._limit}"
        return sql, self._params


# ---------------------------------------------------------------------------
# Migration system
# ---------------------------------------------------------------------------

@dataclass
class Migration:
    version: int
    description: str
    up_sql: str
    down_sql: str


class MigrationRunner:
    def __init__(self, conn: sqlite3.Connection) -> None:
        self._conn = conn
        self._conn.execute("""
            CREATE TABLE IF NOT EXISTS _migrations (
                version INTEGER PRIMARY KEY,
                description TEXT,
                applied_at TEXT
            )
        """)
        self._conn.commit()

    def applied_versions(self) -> set[int]:
        rows = self._conn.execute("SELECT version FROM _migrations").fetchall()
        return {r[0] for r in rows}

    def run(self, migrations: list[Migration]) -> None:
        applied = self.applied_versions()
        pending = [m for m in sorted(migrations, key=lambda m: m.version)
                   if m.version not in applied]
        for m in pending:
            logger.info(f"Applying migration {m.version}: {m.description}")
            self._conn.executescript(m.up_sql)
            self._conn.execute(
                "INSERT INTO _migrations VALUES (?, ?, ?)",
                (m.version, m.description, datetime.utcnow().isoformat()),
            )
            self._conn.commit()

    def rollback(self, migrations: list[Migration], target_version: int) -> None:
        applied = self.applied_versions()
        to_roll = [m for m in sorted(migrations, key=lambda m: m.version, reverse=True)
                   if m.version in applied and m.version > target_version]
        for m in to_roll:
            logger.info(f"Rolling back migration {m.version}: {m.description}")
            self._conn.executescript(m.down_sql)
            self._conn.execute("DELETE FROM _migrations WHERE version = ?", (m.version,))
            self._conn.commit()


# ---------------------------------------------------------------------------
# Database manager
# ---------------------------------------------------------------------------

class DatabaseManager:
    def __init__(self, db_path: str = ":memory:", echo: bool = False) -> None:
        self._db_path = db_path
        self._echo = echo
        self._conn = sqlite3.connect(db_path, check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        self._conn.execute("PRAGMA journal_mode=WAL")
        self._conn.execute("PRAGMA foreign_keys=ON")
        self._migration_runner = MigrationRunner(self._conn)

    @contextmanager
    def transaction(self) -> Generator[sqlite3.Connection, None, None]:
        try:
            yield self._conn
            self._conn.commit()
        except Exception:
            self._conn.rollback()
            raise

    def _log(self, sql: str, params: Any = ()) -> None:
        if self._echo:
            logger.debug(f"SQL: {sql} | PARAMS: {params}")

    def execute(self, sql: str, params: Any = ()) -> sqlite3.Cursor:
        self._log(sql, params)
        return self._conn.execute(sql, params)

    def create_table_from_dataclass(self, cls: type, primary_key: str = "id") -> None:
        columns = []
        for f in dataclass_fields(cls):
            sql_type = py_to_sql_type(f.type if isinstance(f.type, type) else str)
            if f.name == primary_key:
                columns.append(f"{f.name} {sql_type} PRIMARY KEY AUTOINCREMENT")
            else:
                columns.append(f"{f.name} {sql_type}")
        ddl = f"CREATE TABLE IF NOT EXISTS {cls.__name__.lower()} ({', '.join(columns)})"
        self.execute(ddl)
        self._conn.commit()

    def insert(self, table: str, data: dict[str, Any]) -> int:
        cols = ", ".join(data.keys())
        placeholders = ", ".join("?" * len(data))
        sql = f"INSERT INTO {table} ({cols}) VALUES ({placeholders})"
        with self.transaction():
            cur = self.execute(sql, list(data.values()))
        return cur.lastrowid

    def select(self, table: str) -> QueryBuilder:
        return QueryBuilder(table)

    def fetch_all(self, qb: QueryBuilder) -> list[dict[str, Any]]:
        sql, params = qb.build()
        rows = self.execute(sql, params).fetchall()
        return [dict(r) for r in rows]

    def fetch_one(self, qb: QueryBuilder) -> Optional[dict[str, Any]]:
        results = self.fetch_all(qb.limit(1))
        return results[0] if results else None

    def update(self, table: str, data: dict[str, Any], where: str, *params: Any) -> int:
        set_clause = ", ".join(f"{k} = ?" for k in data.keys())
        sql = f"UPDATE {table} SET {set_clause} WHERE {where}"
        with self.transaction():
            cur = self.execute(sql, list(data.values()) + list(params))
        return cur.rowcount

    def delete(self, table: str, where: str, *params: Any) -> int:
        sql = f"DELETE FROM {table} WHERE {where}"
        with self.transaction():
            cur = self.execute(sql, (params,))  # BUG #2: params tuple wrapped in extra tuple; SQLite receives wrong binding type
        return cur.rowcount

    def count(self, table: str, where: str = "1=1", *params: Any) -> int:
        row = self.execute(f"SELECT COUNT(*) FROM {table} WHERE {where}", params).fetchone()
        return row[0]

    def run_migrations(self, migrations: list[Migration]) -> None:
        self._migration_runner.run(migrations)

    def close(self) -> None:
        self._conn.close()


# ---------------------------------------------------------------------------
# Demo
# ---------------------------------------------------------------------------

@dataclass
class User:
    id: int
    name: str
    email: str
    age: int
    created_at: str


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO)

    db = DatabaseManager(echo=True)

    migrations = [
        Migration(
            version=1,
            description="Create users table",
            up_sql="""
                CREATE TABLE IF NOT EXISTS user (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    email TEXT UNIQUE NOT NULL,
                    age INTEGER,
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP
                );
            """,
            down_sql="DROP TABLE IF EXISTS user;",
        ),
        Migration(
            version=2,
            description="Add index on email",
            up_sql="CREATE INDEX IF NOT EXISTS idx_user_email ON user(email);",
            down_sql="DROP INDEX IF EXISTS idx_user_email;",
        ),
    ]
    db.run_migrations(migrations)

    users = [
        {"name": "Alice", "email": "alice@example.com", "age": 30, "created_at": datetime.utcnow().isoformat()},
        {"name": "Bob", "email": "bob@example.com", "age": 25, "created_at": datetime.utcnow().isoformat()},
        {"name": "Charlie", "email": "charlie@example.com", "age": 35, "created_at": datetime.utcnow().isoformat()},
    ]
    for u in users:
        uid = db.insert("user", u)
        print(f"Inserted user id={uid}")

    qb = db.select("user").where("age > ?", 28).order_by("name")
    results = db.fetch_all(qb)
    print("\nUsers older than 28:")
    for r in results:
        print(f"  {r}")

    updated = db.update("user", {"age": 31}, "name = ?", "Alice")
    print(f"\nUpdated {updated} row(s)")

    total = db.count("user")
    print(f"Total users: {total}")

    db.close()
