CREATE TABLE public.archives (
    id bigint NOT NULL,
    user_id smallint NOT NULL,
    source_id smallint,
    instrument_id smallint,
    kind text NOT NULL,
    covers_date date,
    object_key text NOT NULL,
    bytes bigint NOT NULL,
    sha256 text NOT NULL,
    created_at_utc timestamp with time zone DEFAULT now() NOT NULL,
    row_count bigint,
    CONSTRAINT archives_bytes CHECK ((bytes >= 0)),
    CONSTRAINT archives_day_shape CHECK ((((kind = 'pg_dump'::text) AND (instrument_id IS NULL) AND (source_id IS NULL)) OR ((kind <> 'pg_dump'::text) AND (instrument_id IS NOT NULL) AND (source_id IS NOT NULL) AND (covers_date IS NOT NULL)))),
    CONSTRAINT archives_kind CHECK ((kind = ANY (ARRAY['parquet_ticks_day'::text, 'parquet_bars_day'::text, 'pg_dump'::text]))),
    CONSTRAINT archives_row_count CHECK ((row_count >= 0)),
    CONSTRAINT archives_sha256 CHECK ((sha256 ~ '^[0-9a-f]{64}$'::text))
);
ALTER TABLE public.archives ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.archives_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);
CREATE TABLE public.bar_gaps (
    id bigint NOT NULL,
    user_id smallint NOT NULL,
    source_id smallint NOT NULL,
    instrument_id smallint NOT NULL,
    gap_from_utc timestamp with time zone NOT NULL,
    gap_to_utc timestamp with time zone NOT NULL,
    missing_minutes integer NOT NULL,
    detected_at_utc timestamp with time zone DEFAULT now() NOT NULL,
    healed_at_utc timestamp with time zone,
    heal_outcome text
);
ALTER TABLE public.bar_gaps ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.bar_gaps_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);
CREATE TABLE public.bars_1m (
    user_id smallint NOT NULL,
    source_id smallint NOT NULL,
    instrument_id smallint NOT NULL,
    start_utc timestamp with time zone NOT NULL,
    bid_o numeric NOT NULL,
    bid_h numeric NOT NULL,
    bid_l numeric NOT NULL,
    bid_c numeric NOT NULL,
    ask_o numeric NOT NULL,
    ask_h numeric NOT NULL,
    ask_l numeric NOT NULL,
    ask_c numeric NOT NULL,
    ltv bigint
);
CREATE TABLE public.capture_status (
    instance text NOT NULL,
    instrument_id smallint NOT NULL,
    updated_at_utc timestamp with time zone NOT NULL,
    stream_state text NOT NULL,
    market_state text,
    last_tick_at_utc timestamp with time zone,
    last_bar_at_utc timestamp with time zone,
    ticks_total bigint NOT NULL,
    bars_total bigint NOT NULL,
    dropped_ticks bigint NOT NULL,
    malformed bigint NOT NULL,
    reconnects_total bigint NOT NULL,
    db_pending integer
);
CREATE TABLE public.flyway_schema_history (
    installed_rank integer NOT NULL,
    version character varying(50),
    description character varying(200) NOT NULL,
    type character varying(20) NOT NULL,
    script character varying(1000) NOT NULL,
    checksum integer,
    installed_by character varying(100) NOT NULL,
    installed_on timestamp without time zone DEFAULT now() NOT NULL,
    execution_time integer NOT NULL,
    success boolean NOT NULL
);
CREATE TABLE public.instruments (
    id smallint NOT NULL,
    epic text NOT NULL,
    name text
);
ALTER TABLE public.instruments ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.instruments_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);
CREATE TABLE public.job_runs (
    id bigint NOT NULL,
    job_name text NOT NULL,
    instance text NOT NULL,
    started_utc timestamp with time zone NOT NULL,
    finished_utc timestamp with time zone,
    status text NOT NULL,
    detail jsonb,
    user_id smallint NOT NULL,
    source_id smallint,
    instrument_id smallint,
    covers_date date,
    CONSTRAINT job_runs_status CHECK ((status = ANY (ARRAY['succeeded'::text, 'failed'::text])))
);
ALTER TABLE public.job_runs ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.job_runs_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);
CREATE TABLE public.service_events (
    id bigint NOT NULL,
    instance text NOT NULL,
    event_type text NOT NULL,
    event_time_utc timestamp with time zone NOT NULL,
    detail jsonb,
    user_id smallint NOT NULL,
    source_id smallint,
    instrument_id smallint,
    category text NOT NULL,
    severity text NOT NULL,
    correlation_id text,
    recorded_at_utc timestamp with time zone DEFAULT now() NOT NULL
);
ALTER TABLE public.service_events ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.service_events_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);
CREATE TABLE public.sources (
    id smallint NOT NULL,
    name text NOT NULL
);
ALTER TABLE public.sources ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.sources_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);
CREATE TABLE public.ticks (
    id bigint NOT NULL,
    user_id smallint NOT NULL,
    source_id smallint NOT NULL,
    instrument_id smallint NOT NULL,
    ts_utc timestamp with time zone NOT NULL,
    bid numeric NOT NULL,
    ask numeric NOT NULL
);
ALTER TABLE public.ticks ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.ticks_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);
CREATE TABLE public.users (
    id smallint NOT NULL,
    name text NOT NULL
);
ALTER TABLE public.users ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.users_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);
ALTER TABLE ONLY public.archives
    ADD CONSTRAINT archives_object_key_key UNIQUE (object_key);
ALTER TABLE ONLY public.archives
    ADD CONSTRAINT archives_pkey PRIMARY KEY (id);
ALTER TABLE ONLY public.bar_gaps
    ADD CONSTRAINT bar_gaps_pkey PRIMARY KEY (id);
ALTER TABLE ONLY public.bar_gaps
    ADD CONSTRAINT bar_gaps_span UNIQUE (user_id, source_id, instrument_id, gap_from_utc, gap_to_utc);
ALTER TABLE ONLY public.bars_1m
    ADD CONSTRAINT bars_1m_pkey PRIMARY KEY (user_id, source_id, instrument_id, start_utc);
ALTER TABLE ONLY public.capture_status
    ADD CONSTRAINT capture_status_pkey PRIMARY KEY (instance, instrument_id);
ALTER TABLE ONLY public.flyway_schema_history
    ADD CONSTRAINT flyway_schema_history_pk PRIMARY KEY (installed_rank);
ALTER TABLE ONLY public.instruments
    ADD CONSTRAINT instruments_epic_key UNIQUE (epic);
ALTER TABLE ONLY public.instruments
    ADD CONSTRAINT instruments_pkey PRIMARY KEY (id);
ALTER TABLE ONLY public.job_runs
    ADD CONSTRAINT job_runs_pkey PRIMARY KEY (id);
ALTER TABLE ONLY public.service_events
    ADD CONSTRAINT service_events_pkey PRIMARY KEY (id);
ALTER TABLE ONLY public.sources
    ADD CONSTRAINT sources_name_key UNIQUE (name);
ALTER TABLE ONLY public.sources
    ADD CONSTRAINT sources_pkey PRIMARY KEY (id);
ALTER TABLE ONLY public.ticks
    ADD CONSTRAINT ticks_dedupe UNIQUE (user_id, source_id, instrument_id, ts_utc, bid, ask);
ALTER TABLE ONLY public.ticks
    ADD CONSTRAINT ticks_pkey PRIMARY KEY (id);
ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_name_key UNIQUE (name);
ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_pkey PRIMARY KEY (id);
CREATE INDEX archives_by_day ON public.archives USING btree (covers_date DESC);
CREATE UNIQUE INDEX archives_market_day ON public.archives USING btree (user_id, source_id, instrument_id, kind, covers_date);
CREATE INDEX bar_gaps_open_idx ON public.bar_gaps USING btree (instrument_id) WHERE (healed_at_utc IS NULL);
CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success);
CREATE INDEX job_runs_by_market_day ON public.job_runs USING btree (job_name, user_id, source_id, instrument_id, covers_date, started_utc);
CREATE INDEX service_events_feed_idx ON public.service_events USING btree (event_time_utc DESC);
CREATE INDEX service_events_mkt_idx ON public.service_events USING btree (instrument_id, event_time_utc DESC);
CREATE INDEX service_events_sev_idx ON public.service_events USING btree (severity, event_time_utc DESC);
CREATE INDEX ticks_series_idx ON public.ticks USING btree (instrument_id, source_id, user_id, ts_utc);
ALTER TABLE ONLY public.archives
    ADD CONSTRAINT archives_instrument_id_fkey FOREIGN KEY (instrument_id) REFERENCES public.instruments(id);
ALTER TABLE ONLY public.archives
    ADD CONSTRAINT archives_source_id_fkey FOREIGN KEY (source_id) REFERENCES public.sources(id);
ALTER TABLE ONLY public.archives
    ADD CONSTRAINT archives_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);
ALTER TABLE ONLY public.bar_gaps
    ADD CONSTRAINT bar_gaps_instrument_id_fkey FOREIGN KEY (instrument_id) REFERENCES public.instruments(id);
ALTER TABLE ONLY public.bar_gaps
    ADD CONSTRAINT bar_gaps_source_id_fkey FOREIGN KEY (source_id) REFERENCES public.sources(id);
ALTER TABLE ONLY public.bar_gaps
    ADD CONSTRAINT bar_gaps_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);
ALTER TABLE ONLY public.bars_1m
    ADD CONSTRAINT bars_1m_instrument_id_fkey FOREIGN KEY (instrument_id) REFERENCES public.instruments(id);
ALTER TABLE ONLY public.bars_1m
    ADD CONSTRAINT bars_1m_source_id_fkey FOREIGN KEY (source_id) REFERENCES public.sources(id);
ALTER TABLE ONLY public.bars_1m
    ADD CONSTRAINT bars_1m_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);
ALTER TABLE ONLY public.capture_status
    ADD CONSTRAINT capture_status_instrument_id_fkey FOREIGN KEY (instrument_id) REFERENCES public.instruments(id);
ALTER TABLE ONLY public.job_runs
    ADD CONSTRAINT job_runs_instrument_id_fkey FOREIGN KEY (instrument_id) REFERENCES public.instruments(id);
ALTER TABLE ONLY public.job_runs
    ADD CONSTRAINT job_runs_source_id_fkey FOREIGN KEY (source_id) REFERENCES public.sources(id);
ALTER TABLE ONLY public.job_runs
    ADD CONSTRAINT job_runs_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);
ALTER TABLE ONLY public.service_events
    ADD CONSTRAINT service_events_instrument_id_fkey FOREIGN KEY (instrument_id) REFERENCES public.instruments(id);
ALTER TABLE ONLY public.service_events
    ADD CONSTRAINT service_events_source_id_fkey FOREIGN KEY (source_id) REFERENCES public.sources(id);
ALTER TABLE ONLY public.service_events
    ADD CONSTRAINT service_events_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);
ALTER TABLE ONLY public.ticks
    ADD CONSTRAINT ticks_instrument_id_fkey FOREIGN KEY (instrument_id) REFERENCES public.instruments(id);
ALTER TABLE ONLY public.ticks
    ADD CONSTRAINT ticks_source_id_fkey FOREIGN KEY (source_id) REFERENCES public.sources(id);
ALTER TABLE ONLY public.ticks
    ADD CONSTRAINT ticks_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);