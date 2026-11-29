-- Chereta schema (PostgreSQL). Timestamps are epoch milliseconds (BIGINT), same as the original API.

CREATE TABLE users (
  id             BIGSERIAL PRIMARY KEY,
  username       TEXT    NOT NULL,
  name           TEXT    NOT NULL,
  phone          TEXT,
  role           TEXT    NOT NULL CHECK (role IN ('admin','branch','bidder')),
  pass           TEXT    NOT NULL,
  status         TEXT    NOT NULL DEFAULT 'active' CHECK (status IN ('active','suspended')),
  must_change    BOOLEAN NOT NULL DEFAULT FALSE,
  created_at     BIGINT  NOT NULL,
  last_login     BIGINT,
  kind           TEXT    NOT NULL DEFAULT 'branch',
  tin            TEXT    NOT NULL DEFAULT '',
  license        TEXT    NOT NULL DEFAULT '',
  bank_name      TEXT    NOT NULL DEFAULT '',
  bank_account   TEXT    NOT NULL DEFAULT '',
  bank_holder    TEXT    NOT NULL DEFAULT '',
  cpo_payee      TEXT    NOT NULL DEFAULT '',
  office_address TEXT    NOT NULL DEFAULT '',
  office_phone   TEXT    NOT NULL DEFAULT '',
  view_info      TEXT    NOT NULL DEFAULT '',
  ban_until      BIGINT  NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX users_username_lower ON users (lower(username));

CREATE TABLE sessions (
  token_hash TEXT PRIMARY KEY,
  user_id    BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  expires_at BIGINT NOT NULL
);
CREATE INDEX sessions_user ON sessions (user_id);

CREATE SEQUENCE lots_seq START 1;
CREATE TABLE lots (
  seq         BIGINT  PRIMARY KEY,
  id          TEXT    NOT NULL UNIQUE,
  org_id      BIGINT  NOT NULL REFERENCES users(id),
  title       TEXT    NOT NULL,
  descr       TEXT    NOT NULL DEFAULT '',
  cat         TEXT    NOT NULL,
  mode        TEXT    NOT NULL CHECK (mode IN ('live','sealed')),
  initial     BIGINT  NOT NULL,
  price       BIGINT  NOT NULL,
  step        BIGINT  NOT NULL DEFAULT 0,
  end_at      BIGINT  NOT NULL,
  src         TEXT    NOT NULL,
  ref         TEXT    NOT NULL DEFAULT '',
  duty        TEXT    NOT NULL,
  status      TEXT    NOT NULL DEFAULT 'open',
  last_bidder BIGINT,
  bidders     BIGINT  NOT NULL DEFAULT 0,
  photos      BIGINT  NOT NULL DEFAULT 0,
  created_at  BIGINT  NOT NULL,
  closed_at   BIGINT,
  winner_id   BIGINT,
  final_price BIGINT,
  note        TEXT,
  view_info   TEXT    NOT NULL DEFAULT '',
  repeat      BOOLEAN NOT NULL DEFAULT FALSE,
  special     BOOLEAN NOT NULL DEFAULT FALSE,
  approved_at BIGINT,
  tie_users   TEXT
);
CREATE INDEX lots_status ON lots (status, end_at);
CREATE INDEX lots_org ON lots (org_id);

CREATE TABLE photos (
  lot_id TEXT   NOT NULL REFERENCES lots(id) ON DELETE CASCADE,
  idx    BIGINT NOT NULL,
  mime   TEXT   NOT NULL,
  data   BYTEA  NOT NULL,
  PRIMARY KEY (lot_id, idx)
);

CREATE TABLE bids (
  id         BIGSERIAL PRIMARY KEY,
  lot_id     TEXT   NOT NULL REFERENCES lots(id) ON DELETE CASCADE,
  user_id    BIGINT NOT NULL REFERENCES users(id),
  amount     BIGINT NOT NULL,
  ref        TEXT,
  created_at BIGINT NOT NULL
);
CREATE INDEX bids_lot  ON bids (lot_id, amount);
CREATE INDEX bids_user ON bids (user_id, lot_id);

CREATE TABLE orders (
  id         BIGSERIAL PRIMARY KEY,
  lot_id     TEXT    NOT NULL UNIQUE REFERENCES lots(id) ON DELETE CASCADE,
  buyer_id   BIGINT  NOT NULL REFERENCES users(id),
  org_id     BIGINT  NOT NULL REFERENCES users(id),
  amount     BIGINT  NOT NULL,
  fee        BIGINT  NOT NULL,
  deposit    BIGINT  NOT NULL,
  total      BIGINT  NOT NULL,
  status     TEXT    NOT NULL DEFAULT 'awaiting_payment',
  due_at     BIGINT  NOT NULL,
  created_at BIGINT  NOT NULL,
  paid_at    BIGINT,
  pickup_by  BIGINT,
  extended   BOOLEAN NOT NULL DEFAULT FALSE,
  note       TEXT
);
CREATE INDEX orders_org   ON orders (org_id);
CREATE INDEX orders_buyer ON orders (buyer_id);
CREATE INDEX orders_due   ON orders (status, due_at);

CREATE TABLE settings (
  key   TEXT PRIMARY KEY,
  value TEXT NOT NULL
);

CREATE TABLE logos (
  owner   TEXT   PRIMARY KEY,
  mime    TEXT   NOT NULL,
  data    BYTEA  NOT NULL,
  updated BIGINT NOT NULL
);

CREATE TABLE posts (
  id         BIGSERIAL PRIMARY KEY,
  kind       TEXT   NOT NULL CHECK (kind IN ('news','tender')),
  title      TEXT   NOT NULL,
  body       TEXT   NOT NULL,
  org_id     BIGINT,
  ref        TEXT,
  closes_at  BIGINT,
  created_at BIGINT NOT NULL
);

CREATE TABLE audit (
  id       BIGSERIAL PRIMARY KEY,
  ts       BIGINT NOT NULL,
  actor_id BIGINT,
  actor    TEXT,
  action   TEXT NOT NULL,
  target   TEXT,
  detail   TEXT
);

CREATE TABLE entries (
  id         BIGSERIAL PRIMARY KEY,
  lot_id     TEXT    NOT NULL REFERENCES lots(id) ON DELETE CASCADE,
  user_id    BIGINT  NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  doc_ref    TEXT,
  cpo_no     TEXT,
  cpo_bank   TEXT,
  amount     BIGINT  NOT NULL DEFAULT 0,
  attest     BOOLEAN NOT NULL DEFAULT FALSE,
  status     TEXT    NOT NULL CHECK (status IN ('pending','approved','rejected','applied','refund_due','refunded','forfeited')),
  note       TEXT,
  created_at BIGINT  NOT NULL,
  decided_at BIGINT,
  decided_by TEXT,
  refund_ref TEXT,
  UNIQUE (lot_id, user_id)
);
-- A document reference may be used by one live entry only (race-proof version of the old check).
CREATE UNIQUE INDEX entries_doc_ref_live ON entries (doc_ref) WHERE doc_ref IS NOT NULL AND status <> 'rejected';
CREATE INDEX entries_status ON entries (status);

CREATE TABLE forfeits (
  id      BIGSERIAL PRIMARY KEY,
  user_id BIGINT NOT NULL,
  org_id  BIGINT NOT NULL,
  lot_id  TEXT   NOT NULL,
  ts      BIGINT NOT NULL,
  fy      BIGINT NOT NULL
);
CREATE INDEX forfeits_user ON forfeits (user_id, fy);

CREATE TABLE complaints (
  id         BIGSERIAL PRIMARY KEY,
  lot_id     TEXT   NOT NULL REFERENCES lots(id) ON DELETE CASCADE,
  user_id    BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  body       TEXT   NOT NULL,
  created_at BIGINT NOT NULL,
  status     TEXT   NOT NULL DEFAULT 'open',
  reply      TEXT,
  replied_at BIGINT
);
CREATE INDEX complaints_lot ON complaints (lot_id);
