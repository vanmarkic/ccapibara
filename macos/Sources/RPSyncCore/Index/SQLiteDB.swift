import Foundation
import SQLite3

private let SQLITE_TRANSIENT = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

/// Connexion libsqlite3 minimale ; toutes les opérations passent par un verrou récursif.
final class SQLiteDB: @unchecked Sendable {
    private var handle: OpaquePointer?
    private let lock = NSRecursiveLock()

    init(path: String) throws {
        guard sqlite3_open_v2(path, &handle, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE, nil) == SQLITE_OK else {
            let msg = handle.map { String(cString: sqlite3_errmsg($0)) } ?? "?"
            sqlite3_close(handle)
            throw IndexError(description: "ouverture \(path) : \(msg)")
        }
    }

    deinit { sqlite3_close(handle) }

    func locked<T>(_ body: () throws -> T) rethrows -> T { lock.lock(); defer { lock.unlock() }; return try body() }

    var changes: Int { Int(sqlite3_changes(handle)) }

    func run(_ sql: String, _ args: [Any?] = []) throws { try query(sql, args) { _ in } }

    /// Exécute `sql` et appelle `row` pour chaque ligne.
    func query(_ sql: String, _ args: [Any?], row: (OpaquePointer) throws -> Void) throws {
        try locked {
            var stmt: OpaquePointer?
            guard sqlite3_prepare_v2(handle, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { throw error(sql) }
            defer { sqlite3_finalize(stmt) }
            for (i, v) in args.enumerated() { try bind(stmt, Int32(i + 1), v, sql) }
            while true {
                switch sqlite3_step(stmt) {
                case SQLITE_ROW: try row(stmt)
                case SQLITE_DONE: return
                default: throw error(sql)
                }
            }
        }
    }

    private func bind(_ s: OpaquePointer, _ i: Int32, _ v: Any?, _ sql: String) throws {
        let rc: Int32 = switch v {
        case nil: sqlite3_bind_null(s, i)
        case let x as String: sqlite3_bind_text(s, i, x, -1, SQLITE_TRANSIENT)
        case let x as Int: sqlite3_bind_int64(s, i, Int64(x))
        case let x as Bool: sqlite3_bind_int64(s, i, x ? 1 : 0)
        case let x as Date: sqlite3_bind_double(s, i, x.timeIntervalSinceReferenceDate)   // aller-retour exact
        case let x as Double: sqlite3_bind_double(s, i, x)
        default: throw IndexError(description: "type non géré \(type(of: v!)) : \(sql)")
        }
        guard rc == SQLITE_OK else { throw error(sql) }
    }

    private func error(_ sql: String) -> IndexError {
        IndexError(description: "\(String(cString: sqlite3_errmsg(handle))) : \(sql)")
    }
}

func text(_ s: OpaquePointer, _ i: Int32) -> String? {
    sqlite3_column_type(s, i) == SQLITE_NULL ? nil : String(cString: sqlite3_column_text(s, i))
}

func int(_ s: OpaquePointer, _ i: Int32) -> Int? {
    sqlite3_column_type(s, i) == SQLITE_NULL ? nil : Int(sqlite3_column_int64(s, i))
}

func date(_ s: OpaquePointer, _ i: Int32) -> Date? {
    sqlite3_column_type(s, i) == SQLITE_NULL ? nil : Date(timeIntervalSinceReferenceDate: sqlite3_column_double(s, i))
}

func double(_ s: OpaquePointer, _ i: Int32) -> Double { sqlite3_column_double(s, i) }
