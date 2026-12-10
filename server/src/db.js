import { DatabaseSync } from 'node:sqlite'
import { schema } from './schema.js'

export function openDatabase(path) {
  const db = new DatabaseSync(path)
  db.exec('PRAGMA journal_mode = WAL;')
  db.exec(schema)
  return db
}
