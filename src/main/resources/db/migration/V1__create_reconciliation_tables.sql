CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE reports (
    id uuid PRIMARY KEY,
    store_filename text NOT NULL,
    provider_filename text NOT NULL,
    store_hash char(64) NOT NULL,
    provider_hash char(64) NOT NULL,
    rules_version text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    store_total numeric(18,2) NOT NULL,
    provider_total numeric(18,2) NOT NULL,
    item_count integer NOT NULL,
    problem_count integer NOT NULL,
    UNIQUE (store_hash, provider_hash, rules_version)
);

CREATE TABLE reconciliation_items (
    report_id uuid NOT NULL REFERENCES reports(id),
    item_no integer NOT NULL,
    payment_id text NOT NULL,
    status text NOT NULL CHECK (status IN ('DUPLICATE','STORE_ONLY','PROVIDER_ONLY','ORDER_CONFLICT','AMOUNT_MISMATCH','MATCHED')),
    store_total numeric(18,2) NOT NULL,
    provider_total numeric(18,2) NOT NULL,
    difference numeric(18,2) GENERATED ALWAYS AS (store_total - provider_total) STORED,
    PRIMARY KEY (report_id, item_no)
);
-- A fixed-size index key also supports identifiers larger than a B-tree page.
CREATE UNIQUE INDEX reconciliation_payment ON reconciliation_items(report_id, digest(payment_id,'sha256'));
CREATE INDEX reconciliation_status ON reconciliation_items(report_id,status,item_no);

CREATE TABLE source_rows (
    report_id uuid NOT NULL,
    item_no integer NOT NULL,
    source text NOT NULL CHECK (source IN ('store','provider')),
    record_no integer NOT NULL CHECK (record_no >= 2),
    raw_payment_id text NOT NULL,
    raw_order_id text NOT NULL,
    raw_amount text NOT NULL,
    raw_currency text NOT NULL,
    payment_id text NOT NULL,
    order_id text NOT NULL,
    amount numeric(18,2) NOT NULL CHECK (amount > 0),
    currency text NOT NULL CHECK (currency = 'RUB'),
    PRIMARY KEY (report_id,source,record_no),
    FOREIGN KEY (report_id,item_no) REFERENCES reconciliation_items(report_id,item_no)
);
CREATE INDEX source_rows_item ON source_rows(report_id,item_no,source,record_no);
