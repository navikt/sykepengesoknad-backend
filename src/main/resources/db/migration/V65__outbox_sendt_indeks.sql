CREATE INDEX IF NOT EXISTS outbox_sendt_timestamp_idx ON outbox (sendt_timestamp) WHERE sendt_timestamp IS NOT NULL;
