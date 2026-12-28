package com.artemchep.keyguard.provider.nativeaccount.store

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.TransactionCallbacks
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.nativeaccount.NativeTestAccount
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import java.util.concurrent.atomic.AtomicLong

/** TEST ONLY: a store of [this] account in [transaction] that takes and publishes through [snapshots]. */
internal fun NativeTestAccount.sharedStore(
    snapshots: NativeStatementSnapshots,
    transaction: TransactionCallbacks,
    database: Database = this.database,
) = NativeAccountStore(database, token, primitives, shared = snapshots.within(transaction))

/** TEST ONLY: a store of [this] device in [transaction] that takes and publishes through [snapshots]. */
internal fun SyncDevice.sharedStore(
    snapshots: NativeStatementSnapshots,
    transaction: TransactionCallbacks,
    database: Database = this.database,
) = NativeAccountStore(database, token, primitives, shared = snapshots.within(transaction))

/**
 * TEST ONLY: [inner] with the snapshot oracle: every committed
 * transaction that writes a statement row raises the account's number after its last write.
 *
 * Triggers in the database's own schema, which every connection to it runs, note each write to
 * `nativeStatement` by account, tagged with the mark of the transaction that wrote it; a raise of
 * the account's number, or its state row made, forgets the notes of that account with the same
 * mark. Each outermost transaction of this driver writes a new mark first, in the transaction:
 * from then on no other connection writes until it ends, and a rollback takes the mark and its
 * notes back. At its commit, a note left with its mark, of an account that still exists, is a
 * write no raise followed: kept in [unraised]. The evidence of one transaction is its own: another
 * transaction, of this connection or another, that begins or raises before the check neither
 * forgets nor adds to it. A write outside a transaction of this driver, a test's own edit of a
 * fixture, carries the mark of a transaction already checked, and is never reported. [seen]
 * counts each kind of write, so that a test sees its writes were noted at all.
 */
internal class SnapshotOracleDriver(private val inner: SqlDriver) : SqlDriver by inner {
    /** Each write a commit left without a raise after it: "account kind". */
    val unraised = mutableListOf<String>()

    /** TEST ONLY: runs between a commit of this driver and its check: what another connection does then. */
    var beforeCheck: (() -> Unit)? = null

    private var installed = false

    override fun newTransaction(): QueryResult<Transacter.Transaction> {
        val outermost = inner.currentTransaction() == null
        if (outermost) install()
        val transaction = inner.newTransaction()
        if (outermost) {
            val mark = MARKS.incrementAndGet()
            inner.execute(null, "INSERT OR REPLACE INTO snapshotOracleMark (id, mark) VALUES (1, ?)", 1) {
                bindLong(0, mark)
            }
            transaction.value.afterCommit {
                beforeCheck?.invoke()
                unraised += left(mark)
                inner.execute(null, "DELETE FROM snapshotOracleNote WHERE mark = ?", 1) { bindLong(0, mark) }
            }
        }
        return transaction
    }

    /** Puts the oracle's tables and triggers in the schema, once the schema is there. */
    fun install() {
        if (installed) return
        ORACLE_SCHEMA.forEach { inner.execute(null, it, 0) }
        installed = true
    }

    /** How many writes of [kind] (`insert`, `state`, `signatures`, `other`, `delete`) were noted. */
    fun seen(kind: String): Long = inner.executeQuery(
        identifier = null,
        sql = "SELECT COUNT(*) FROM snapshotOracleSeen WHERE kind = ?",
        mapper = { cursor ->
            cursor.next()
            QueryResult.Value(checkNotNull(cursor.getLong(0)))
        },
        parameters = 1,
    ) { bindString(0, kind) }.value

    private fun left(mark: Long): List<String> = inner.executeQuery(
        identifier = null,
        sql = "SELECT n.accountId, n.kind FROM snapshotOracleNote n " +
            "WHERE n.mark = ? AND EXISTS (SELECT 1 FROM account a WHERE a.accountId = n.accountId)",
        mapper = { cursor ->
            val out = mutableListOf<String>()
            while (cursor.next().value) out += "${cursor.getString(0)} ${cursor.getString(1)}"
            QueryResult.Value(out)
        },
        parameters = 1,
    ) { bindLong(0, mark) }.value

    private companion object {
        /** The marks of the transactions of every oracle of this process: each new. */
        val MARKS = AtomicLong()
    }
}

/** The mark of the transaction that writes now, as the triggers read it. */
private const val MARK = "(SELECT mark FROM snapshotOracleMark WHERE id = 1)"

private val ORACLE_SCHEMA = listOf(
    "CREATE TABLE IF NOT EXISTS snapshotOracleMark (id INTEGER PRIMARY KEY, mark INTEGER NOT NULL)",
    "CREATE TABLE IF NOT EXISTS snapshotOracleNote (accountId TEXT NOT NULL, kind TEXT NOT NULL, mark INTEGER)",
    "CREATE TABLE IF NOT EXISTS snapshotOracleSeen (kind TEXT NOT NULL)",
    """
    CREATE TRIGGER IF NOT EXISTS snapshotOracle_insert AFTER INSERT ON nativeStatement
    BEGIN
      INSERT INTO snapshotOracleNote VALUES (new.accountId, 'insert', $MARK);
      INSERT INTO snapshotOracleSeen VALUES ('insert');
    END
    """.trimIndent(),
    """
    CREATE TRIGGER IF NOT EXISTS snapshotOracle_update AFTER UPDATE ON nativeStatement
    BEGIN
      INSERT INTO snapshotOracleNote VALUES (new.accountId, 'update', $MARK);
      INSERT INTO snapshotOracleSeen VALUES (
        CASE
          WHEN new.state IS NOT old.state OR new.bytes IS NOT old.bytes THEN 'state'
          WHEN new.personSigned IS NOT old.personSigned OR new.deviceSigned IS NOT old.deviceSigned THEN 'signatures'
          ELSE 'other'
        END
      );
    END
    """.trimIndent(),
    """
    CREATE TRIGGER IF NOT EXISTS snapshotOracle_delete AFTER DELETE ON nativeStatement
    BEGIN
      INSERT INTO snapshotOracleNote VALUES (old.accountId, 'delete', $MARK);
      INSERT INTO snapshotOracleSeen VALUES ('delete');
    END
    """.trimIndent(),
    """
    CREATE TRIGGER IF NOT EXISTS snapshotOracle_raise AFTER UPDATE OF stateNumber ON nativeAccountState
    WHEN new.stateNumber > old.stateNumber
    BEGIN
      DELETE FROM snapshotOracleNote WHERE accountId = new.accountId AND mark IS $MARK;
    END
    """.trimIndent(),
    """
    CREATE TRIGGER IF NOT EXISTS snapshotOracle_made AFTER INSERT ON nativeAccountState
    BEGIN
      DELETE FROM snapshotOracleNote WHERE accountId = new.accountId AND mark IS $MARK;
    END
    """.trimIndent(),
)

/**
 * TEST ONLY: what was read of `nativeStatement` through [inner]: full loads of an account's
 * statements, point reads of one statement, bulk reads of the stored bytes; and the bytes of the
 * `bytes` column that loads, point reads and reads of many by id to decode returned, which a store
 * decodes ([StatementReads.decoded]), and that reads of many by id to copy returned, which a kept
 * copy copies as they are ([StatementReads.copied]).
 */
internal class StatementReadsDriver(private val inner: SqlDriver) : SqlDriver by inner {
    private val loads = AtomicLong()
    private val pointReads = AtomicLong()
    private val bulkReads = AtomicLong()
    private val decoded = AtomicLong()
    private val copied = AtomicLong()

    fun counts() = StatementReads(
        loads = loads.get(),
        pointReads = pointReads.get(),
        bulkReads = bulkReads.get(),
        decoded = decoded.get(),
        copied = copied.get(),
    )

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        val counted = if ("FROM nativeStatement" in sql) bytesColumnOf(sql.trim()) else null
        val counting: (SqlCursor) -> QueryResult<R> = counted
            ?.let { (column, bytes) -> { cursor -> mapper(BytesCounted(cursor, column, bytes)) } }
            ?: mapper
        return inner.executeQuery(identifier, sql, counting, parameters, binders)
    }

    /** Counts the read [text] of `nativeStatement`; the column of its bytes and what they count toward, if any. */
    private fun bytesColumnOf(text: String): Pair<Int, AtomicLong>? {
        when {
            text.startsWith("SELECT nativeStatement.") && text.endsWith("accountId == ?") -> loads.incrementAndGet()
            text.endsWith("statementId == ?") || text.endsWith("state != 'void'") -> pointReads.incrementAndGet()
            text.startsWith("SELECT statementId, bytes") -> bulkReads.incrementAndGet()
        }
        return when {
            // Whole rows: a load, or a point read of one by its id.
            text.startsWith("SELECT nativeStatement.") -> text.columns().indexOf("nativeStatement.bytes") to decoded

            // The bytes of many statements a kept copy reads at once, as stored (`getCopiedBytesOf`).
            text.startsWith("SELECT statementId, bytes AS copiedBytes") -> 1 to copied

            // The objects of many statements a store reads at once, by their ids (`getStoredBytesOf`).
            text.startsWith("SELECT statementId, bytes") -> 1 to decoded

            text.startsWith("SELECT bytes") -> 0 to decoded

            else -> null
        }
    }

    private fun String.columns(): List<String> =
        substringAfter("SELECT ").substringBefore("FROM ").split(",").map { it.trim() }
}

/** TEST ONLY: counts of [StatementReadsDriver]. */
internal data class StatementReads(
    val loads: Long,
    val pointReads: Long,
    val bulkReads: Long,
    val decoded: Long,
    val copied: Long,
) {
    operator fun minus(other: StatementReads) = StatementReads(
        loads = loads - other.loads,
        pointReads = pointReads - other.pointReads,
        bulkReads = bulkReads - other.bulkReads,
        decoded = decoded - other.decoded,
        copied = copied - other.copied,
    )
}

private class BytesCounted(
    private val inner: SqlCursor,
    private val column: Int,
    private val bytes: AtomicLong,
) : SqlCursor by inner {
    override fun getBytes(index: Int): ByteArray? = inner.getBytes(index)
        ?.also { if (index == column) bytes.addAndGet(it.size.toLong()) }
}
