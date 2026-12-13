export const schema = `
    CREATE TABLE IF NOT EXISTS users (
      id TEXT PRIMARY KEY, email TEXT NOT NULL UNIQUE, name TEXT, avatar_url TEXT
    );
    CREATE TABLE IF NOT EXISTS user_registration (
      user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
      gender TEXT NOT NULL CHECK (gender IN ('male', 'female', 'other')),
      birth_date TEXT NOT NULL
    );
    CREATE TABLE IF NOT EXISTS devices (
      id TEXT PRIMARY KEY, user_id TEXT NOT NULL REFERENCES users(id), name TEXT NOT NULL
    );
    CREATE TABLE IF NOT EXISTS sessions (
      token_hash TEXT PRIMARY KEY, user_id TEXT NOT NULL REFERENCES users(id),
      device_id TEXT NOT NULL REFERENCES devices(id), expires_at INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS email_codes (
      email TEXT PRIMARY KEY, digest TEXT NOT NULL, expires_at INTEGER NOT NULL,
      resend_at INTEGER NOT NULL, attempts INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS phone_logins (
      token_hash TEXT PRIMARY KEY, email TEXT NOT NULL, digest TEXT,
      attempts INTEGER NOT NULL DEFAULT 0, expires_at INTEGER NOT NULL
    );
    CREATE INDEX IF NOT EXISTS phone_login_expiry ON phone_logins(expires_at);
    CREATE TABLE IF NOT EXISTS pairs (
      id TEXT PRIMARY KEY, created_at INTEGER NOT NULL, ended_at INTEGER
    );
    CREATE TABLE IF NOT EXISTS pair_members (
      pair_id TEXT NOT NULL REFERENCES pairs(id), user_id TEXT NOT NULL REFERENCES users(id),
      left_at INTEGER, PRIMARY KEY (pair_id, user_id)
    );
    CREATE UNIQUE INDEX IF NOT EXISTS one_active_pair ON pair_members(user_id) WHERE left_at IS NULL;
    CREATE TABLE IF NOT EXISTS pair_presence (
      pair_id TEXT NOT NULL, user_id TEXT NOT NULL, last_seen_at INTEGER NOT NULL,
      PRIMARY KEY (pair_id, user_id), FOREIGN KEY (pair_id, user_id) REFERENCES pair_members(pair_id, user_id)
    );
    CREATE TABLE IF NOT EXISTS chat_read_receipts (
      pair_id TEXT NOT NULL, user_id TEXT NOT NULL, through_id INTEGER NOT NULL,
      PRIMARY KEY (pair_id, user_id),
      FOREIGN KEY (pair_id, user_id) REFERENCES pair_members(pair_id, user_id)
    );
    CREATE TABLE IF NOT EXISTS invites (
      token_hash TEXT PRIMARY KEY, user_id TEXT NOT NULL REFERENCES users(id), expires_at INTEGER NOT NULL
    );
    CREATE UNIQUE INDEX IF NOT EXISTS one_invite ON invites(user_id);
    CREATE TABLE IF NOT EXISTS invite_codes (
      digest TEXT PRIMARY KEY, token_hash TEXT NOT NULL UNIQUE REFERENCES invites(token_hash) ON DELETE CASCADE,
      expires_at INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS demo_sessions (
      token_hash TEXT PRIMARY KEY, invite_hash TEXT NOT NULL, user_id TEXT NOT NULL UNIQUE REFERENCES users(id),
      pair_id TEXT NOT NULL UNIQUE REFERENCES pairs(id), expires_at INTEGER NOT NULL
    );
    CREATE INDEX IF NOT EXISTS demo_expiry ON demo_sessions(expires_at);
    CREATE TABLE IF NOT EXISTS pair_entries (
      id INTEGER PRIMARY KEY AUTOINCREMENT, pair_id TEXT NOT NULL REFERENCES pairs(id),
      author_id TEXT NOT NULL REFERENCES users(id), request_id TEXT NOT NULL,
      kind TEXT NOT NULL, text TEXT NOT NULL, folder_id INTEGER, done INTEGER NOT NULL DEFAULT 0,
      deleted INTEGER NOT NULL DEFAULT 0, UNIQUE(pair_id, author_id, request_id)
    );
    CREATE INDEX IF NOT EXISTS pair_entries_visible ON pair_entries(pair_id, deleted, id);
    CREATE TABLE IF NOT EXISTS task_details (
      entry_id INTEGER PRIMARY KEY REFERENCES pair_entries(id) ON DELETE CASCADE,
      created_at_ms INTEGER, creation_hash TEXT, note TEXT NOT NULL DEFAULT '',
      due_day TEXT, due_at_ms INTEGER, assignee_id TEXT REFERENCES users(id),
      completed_at_ms INTEGER, completed_by TEXT REFERENCES users(id),
      revision INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS task_planning (
      entry_id INTEGER PRIMARY KEY REFERENCES pair_entries(id) ON DELETE CASCADE,
      repeat_rule TEXT NOT NULL, remind_rule TEXT NOT NULL, time_zone TEXT,
      anchor_day INTEGER, local_time TEXT, remind_at_ms INTEGER,
      previous_entry_id INTEGER UNIQUE REFERENCES pair_entries(id) ON DELETE SET NULL,
      previous_completion_revision INTEGER
    );
    CREATE TABLE IF NOT EXISTS task_checklist (
      entry_id INTEGER NOT NULL REFERENCES pair_entries(id) ON DELETE CASCADE,
      item_id TEXT NOT NULL, position INTEGER NOT NULL, text TEXT NOT NULL, done INTEGER NOT NULL DEFAULT 0,
      PRIMARY KEY (entry_id, item_id)
    );
    CREATE TABLE IF NOT EXISTS chat_message_times (
      entry_id INTEGER PRIMARY KEY REFERENCES pair_entries(id) ON DELETE CASCADE,
      sent_at_ms INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS chat_message_details (
      entry_id INTEGER PRIMARY KEY REFERENCES pair_entries(id) ON DELETE CASCADE,
      reply_to INTEGER REFERENCES pair_entries(id) ON DELETE SET NULL, edited_at_ms INTEGER
    );
    CREATE TABLE IF NOT EXISTS chat_requests (
      entry_id INTEGER PRIMARY KEY REFERENCES pair_entries(id) ON DELETE CASCADE,
      payload TEXT NOT NULL
    );
    CREATE TABLE IF NOT EXISTS pickup_trips (
      entry_id INTEGER PRIMARY KEY REFERENCES chat_requests(entry_id) ON DELETE CASCADE,
      trip_id TEXT NOT NULL, sequence INTEGER NOT NULL,
      state TEXT NOT NULL CHECK (state IN ('driving', 'arrived', 'cancelled')),
      eta_ms INTEGER, updated_at_ms INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS chat_message_hidden (
      entry_id INTEGER NOT NULL REFERENCES pair_entries(id) ON DELETE CASCADE,
      user_id TEXT NOT NULL REFERENCES users(id), PRIMARY KEY (entry_id, user_id)
    );
    CREATE TABLE IF NOT EXISTS chat_reactions (
      entry_id INTEGER NOT NULL REFERENCES pair_entries(id) ON DELETE CASCADE,
      user_id TEXT NOT NULL REFERENCES users(id), emoji TEXT NOT NULL,
      PRIMARY KEY (entry_id, user_id)
    );
    CREATE TABLE IF NOT EXISTS chat_attachments (
      entry_id INTEGER PRIMARY KEY REFERENCES pair_entries(id) ON DELETE CASCADE,
      kind TEXT NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL, size INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS chat_attachment_chunks (
      entry_id INTEGER NOT NULL REFERENCES chat_attachments(entry_id) ON DELETE CASCADE,
      part INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY (entry_id, part)
    );
    CREATE TABLE IF NOT EXISTS chat_album_photos (
      entry_id INTEGER NOT NULL REFERENCES chat_attachments(entry_id) ON DELETE CASCADE,
      position INTEGER NOT NULL CHECK (position > 0),
      name TEXT NOT NULL, mime TEXT NOT NULL, size INTEGER NOT NULL,
      PRIMARY KEY (entry_id, position)
    );
    CREATE TABLE IF NOT EXISTS chat_album_chunks (
      entry_id INTEGER NOT NULL, position INTEGER NOT NULL, part INTEGER NOT NULL, bytes BLOB NOT NULL,
      PRIMARY KEY (entry_id, position, part),
      FOREIGN KEY (entry_id, position) REFERENCES chat_album_photos(entry_id, position) ON DELETE CASCADE
    );
    CREATE TABLE IF NOT EXISTS map_preferences (
      pair_id TEXT NOT NULL, user_id TEXT NOT NULL,
      home_lat REAL, home_lon REAL, home_since INTEGER,
      share_battery INTEGER CHECK (share_battery IN (0, 1)),
      PRIMARY KEY (pair_id, user_id),
      FOREIGN KEY (pair_id, user_id) REFERENCES pair_members(pair_id, user_id) ON DELETE CASCADE
    );
    CREATE TABLE IF NOT EXISTS location_settings (
      pair_id TEXT NOT NULL, user_id TEXT NOT NULL, enabled_at INTEGER NOT NULL,
      last_captured_at INTEGER,
      PRIMARY KEY (pair_id, user_id), FOREIGN KEY (pair_id, user_id) REFERENCES pair_members(pair_id, user_id)
    );
    CREATE TABLE IF NOT EXISTS home_watch (
      pair_id TEXT NOT NULL, user_id TEXT NOT NULL, watch_id TEXT NOT NULL,
      since INTEGER NOT NULL, confirmed_at INTEGER NOT NULL,
      PRIMARY KEY (pair_id, user_id),
      FOREIGN KEY (pair_id, user_id) REFERENCES location_settings(pair_id, user_id) ON DELETE CASCADE
    );
    CREATE TABLE IF NOT EXISTS latest_locations (
      pair_id TEXT NOT NULL, user_id TEXT NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL,
      accuracy_m REAL NOT NULL, captured_at INTEGER NOT NULL, received_at INTEGER NOT NULL,
      expires_at INTEGER NOT NULL,
      PRIMARY KEY (pair_id, user_id), FOREIGN KEY (pair_id, user_id) REFERENCES pair_members(pair_id, user_id)
    );
    CREATE TABLE IF NOT EXISTS location_activity (
      pair_id TEXT NOT NULL, user_id TEXT NOT NULL,
      anchor_lat REAL, anchor_lon REAL, area_since INTEGER, last_area_fix INTEGER,
      observed_at INTEGER NOT NULL, speed_mps REAL, battery_percent INTEGER,
      PRIMARY KEY (pair_id, user_id),
      FOREIGN KEY (pair_id, user_id) REFERENCES location_settings(pair_id, user_id) ON DELETE CASCADE
    );
`
