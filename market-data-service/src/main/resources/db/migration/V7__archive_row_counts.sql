-- archives: how many rows each archived object holds, so a re-run that would replace a ticks file with a smaller one is
-- refused, and the prune can check a file it reads back. Rows written before this migration take the count their run
-- reported (job_runs' detail of the latest successful archive of that market-day); one with no such run stays unknown.
ALTER TABLE archives ADD COLUMN row_count bigint CONSTRAINT archives_row_count CHECK (row_count >= 0);

UPDATE archives a SET row_count = (CASE a.kind WHEN 'parquet_ticks_day' THEN r.detail ->> 'ticks'
                                               ELSE r.detail ->> 'bars' END)::bigint
FROM (SELECT DISTINCT ON (user_id, source_id, instrument_id, covers_date)
             user_id, source_id, instrument_id, covers_date, detail
      FROM job_runs
      WHERE job_name = 'archive' AND status = 'succeeded'
      ORDER BY user_id, source_id, instrument_id, covers_date, started_utc DESC) r
WHERE a.kind IN ('parquet_ticks_day', 'parquet_bars_day')
  AND a.user_id = r.user_id AND a.source_id = r.source_id AND a.instrument_id = r.instrument_id
  AND a.covers_date = r.covers_date;
