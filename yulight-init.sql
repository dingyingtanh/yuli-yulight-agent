-- 郁光图片编辑器 PostgreSQL 17 初始化脚本
-- 在已经创建的空数据库中执行整份脚本，编码为 UTF-8。
-- 包含 Flyway V1–V11 对应的表、索引、约束及迁移记录。
-- 账号初始只有 editor 占位记录，首次启用由应用启动配置完成。

BEGIN;

--
-- PostgreSQL database dump
--


-- Dumped from database version 17.12
-- Dumped by pg_dump version 17.12

SET LOCAL statement_timeout = 0;
SET LOCAL lock_timeout = 0;
SET LOCAL idle_in_transaction_session_timeout = 0;
SET LOCAL transaction_timeout = 0;
SET LOCAL client_encoding = 'UTF8';
SET LOCAL standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', true);
SET LOCAL check_function_bodies = false;
SET LOCAL xmloption = content;
SET LOCAL client_min_messages = warning;
SET LOCAL row_security = off;

SET LOCAL default_tablespace = '';

SET LOCAL default_table_access_method = heap;

--
-- Name: asset; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.asset (
    id uuid NOT NULL,
    owner_id character varying(160) NOT NULL,
    object_key character varying(128) NOT NULL,
    media_type character varying(24) NOT NULL,
    width integer NOT NULL,
    height integer NOT NULL,
    sha256 character(64) NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    library_source character varying(16),
    original_filename character varying(200),
    library_name character varying(120),
    category character varying(40),
    favorite boolean DEFAULT false NOT NULL,
    byte_size bigint,
    CONSTRAINT asset_byte_size_check CHECK ((byte_size > 0)),
    CONSTRAINT asset_height_check CHECK ((height > 0)),
    CONSTRAINT asset_library_source_check CHECK (((library_source)::text = ANY ((ARRAY['UPLOAD'::character varying, 'GENERATED'::character varying, 'UNKNOWN'::character varying])::text[]))),
    CONSTRAINT asset_width_check CHECK ((width > 0))
);


--
-- Name: edit_plan; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.edit_plan (
    id uuid NOT NULL,
    owner_id text NOT NULL,
    project_id uuid NOT NULL,
    base_revision bigint NOT NULL,
    status text DEFAULT 'AWAITING_CONFIRMATION'::text NOT NULL,
    run_id uuid,
    tool_version integer DEFAULT 1 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: editor_account; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.editor_account (
    username text NOT NULL,
    login_key text,
    password_hash character varying(255),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    legacy_owner boolean DEFAULT false NOT NULL,
    CONSTRAINT editor_account_check CHECK (((login_key IS NULL) = (password_hash IS NULL)))
);


--
-- Name: flyway_schema_history; Type: TABLE; Schema: public; Owner: -
--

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


--
-- Name: job; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.job (
    run_id uuid NOT NULL,
    "position" integer NOT NULL,
    status text DEFAULT 'QUEUED'::text NOT NULL,
    available_at timestamp with time zone DEFAULT now() NOT NULL,
    lease_until timestamp with time zone,
    lease_token uuid,
    attempts integer DEFAULT 0 NOT NULL,
    provider_intent boolean DEFAULT false NOT NULL,
    provider_ticket text,
    provider_started_at timestamp with time zone,
    model_usage_id uuid
);


--
-- Name: model_usage; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.model_usage (
    id uuid NOT NULL,
    attempt_order bigint NOT NULL,
    owner_id text NOT NULL,
    kind character varying(20) NOT NULL,
    usage_date date NOT NULL,
    units integer NOT NULL,
    run_id uuid,
    project_id uuid,
    request_key character varying(128),
    status character varying(16) NOT NULL,
    model text,
    mock_provider boolean DEFAULT false NOT NULL,
    image_rate numeric,
    input_rate numeric,
    output_rate numeric,
    image_count integer,
    prompt_tokens integer,
    completion_tokens integer,
    estimated_cost_cny numeric,
    created_at timestamp with time zone DEFAULT clock_timestamp() NOT NULL,
    CONSTRAINT model_usage_check CHECK (((((kind)::text = 'PLAN'::text) AND (run_id IS NULL) AND (project_id IS NOT NULL)) OR (((kind)::text <> 'PLAN'::text) AND (run_id IS NOT NULL) AND (project_id IS NULL) AND (request_key IS NULL)))),
    CONSTRAINT model_usage_completion_tokens_check CHECK ((completion_tokens >= 0)),
    CONSTRAINT model_usage_estimated_cost_cny_check CHECK ((estimated_cost_cny >= (0)::numeric)),
    CONSTRAINT model_usage_image_count_check CHECK ((image_count >= 0)),
    CONSTRAINT model_usage_image_rate_check CHECK ((image_rate >= (0)::numeric)),
    CONSTRAINT model_usage_input_rate_check CHECK ((input_rate >= (0)::numeric)),
    CONSTRAINT model_usage_kind_check CHECK (((kind)::text = ANY ((ARRAY['GENERATION'::character varying, 'PLAN'::character varying, 'REGION_CLOUD'::character varying])::text[]))),
    CONSTRAINT model_usage_output_rate_check CHECK ((output_rate >= (0)::numeric)),
    CONSTRAINT model_usage_prompt_tokens_check CHECK ((prompt_tokens >= 0)),
    CONSTRAINT model_usage_status_check CHECK (((status)::text = ANY ((ARRAY['QUEUED'::character varying, 'SUBMITTED'::character varying, 'COMPLETED'::character varying])::text[]))),
    CONSTRAINT model_usage_units_check CHECK ((units > 0))
);


--
-- Name: model_usage_attempt_order_seq; Type: SEQUENCE; Schema: public; Owner: -
--

ALTER TABLE public.model_usage ALTER COLUMN attempt_order ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.model_usage_attempt_order_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Name: plan_step; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.plan_step (
    plan_id uuid NOT NULL,
    "position" integer NOT NULL,
    specification jsonb NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    output_version bigint
);


--
-- Name: project; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.project (
    id uuid NOT NULL,
    owner_id character varying(160) NOT NULL,
    title character varying(120) NOT NULL,
    revision bigint NOT NULL,
    head_version_id uuid,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT project_revision_check CHECK ((revision > 0))
);


--
-- Name: project_redo; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.project_redo (
    project_id uuid NOT NULL,
    version_id uuid NOT NULL,
    "position" bigint NOT NULL
);


--
-- Name: project_version; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.project_version (
    id uuid NOT NULL,
    project_id uuid NOT NULL,
    previous_version_id uuid,
    document jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    source text,
    tool_id text,
    run_id uuid,
    step_number integer,
    CONSTRAINT project_version_step_number_check CHECK ((step_number > 0))
);


--
-- Name: request_deduplication; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.request_deduplication (
    owner_id text NOT NULL,
    scope text NOT NULL,
    request_key character varying(128) NOT NULL,
    payload_sha character(64) NOT NULL,
    response jsonb,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: run; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.run (
    id uuid NOT NULL,
    owner_id text NOT NULL,
    project_id uuid,
    plan_id uuid,
    expected_revision bigint,
    kind text NOT NULL,
    payload jsonb NOT NULL,
    status text DEFAULT 'QUEUED'::text NOT NULL,
    asset_ids jsonb DEFAULT '[]'::jsonb NOT NULL,
    message text,
    last_event_sequence bigint DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    generation_model text
);


--
-- Name: run_event; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.run_event (
    run_id uuid NOT NULL,
    sequence bigint NOT NULL,
    payload jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: asset asset_object_key_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset
    ADD CONSTRAINT asset_object_key_key UNIQUE (object_key);


--
-- Name: asset asset_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset
    ADD CONSTRAINT asset_pkey PRIMARY KEY (id);


--
-- Name: edit_plan edit_plan_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.edit_plan
    ADD CONSTRAINT edit_plan_pkey PRIMARY KEY (id);


--
-- Name: editor_account editor_account_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.editor_account
    ADD CONSTRAINT editor_account_pkey PRIMARY KEY (username);


--
-- Name: flyway_schema_history flyway_schema_history_pk; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.flyway_schema_history
    ADD CONSTRAINT flyway_schema_history_pk PRIMARY KEY (installed_rank);


--
-- Name: job job_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.job
    ADD CONSTRAINT job_pkey PRIMARY KEY (run_id, "position");


--
-- Name: model_usage model_usage_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.model_usage
    ADD CONSTRAINT model_usage_pkey PRIMARY KEY (id);


--
-- Name: plan_step plan_step_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.plan_step
    ADD CONSTRAINT plan_step_pkey PRIMARY KEY (plan_id, "position");


--
-- Name: project project_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project
    ADD CONSTRAINT project_pkey PRIMARY KEY (id);


--
-- Name: project_redo project_redo_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_redo
    ADD CONSTRAINT project_redo_pkey PRIMARY KEY (project_id, "position");


--
-- Name: project_version project_version_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_version
    ADD CONSTRAINT project_version_pkey PRIMARY KEY (id);


--
-- Name: project_version project_version_project_id_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_version
    ADD CONSTRAINT project_version_project_id_id_key UNIQUE (project_id, id);


--
-- Name: request_deduplication request_deduplication_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.request_deduplication
    ADD CONSTRAINT request_deduplication_pkey PRIMARY KEY (owner_id, scope, request_key);


--
-- Name: run_event run_event_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.run_event
    ADD CONSTRAINT run_event_pkey PRIMARY KEY (run_id, sequence);


--
-- Name: run run_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.run
    ADD CONSTRAINT run_pkey PRIMARY KEY (id);


--
-- Name: active_plan_per_project; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX active_plan_per_project ON public.run USING btree (project_id) WHERE ((plan_id IS NOT NULL) AND (status = ANY (ARRAY['QUEUED'::text, 'RUNNING'::text])));


--
-- Name: asset_library_page_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX asset_library_page_idx ON public.asset USING btree (owner_id, created_at DESC, id DESC) WHERE (library_source IS NOT NULL);


--
-- Name: asset_storage_owner_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX asset_storage_owner_idx ON public.asset USING btree (owner_id, id) INCLUDE (byte_size);


--
-- Name: editor_account_login_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX editor_account_login_idx ON public.editor_account USING btree (login_key);


--
-- Name: editor_account_new_login_uk; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX editor_account_new_login_uk ON public.editor_account USING btree (login_key) WHERE (NOT legacy_owner);


--
-- Name: flyway_schema_history_s_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success);


--
-- Name: job_dispatch; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX job_dispatch ON public.job USING btree (available_at) WHERE (status = ANY (ARRAY['QUEUED'::text, 'RUNNING'::text]));


--
-- Name: model_usage_owner_date_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX model_usage_owner_date_idx ON public.model_usage USING btree (owner_id, usage_date DESC, kind);


--
-- Name: model_usage_plan_request_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX model_usage_plan_request_idx ON public.model_usage USING btree (owner_id, project_id, request_key) WHERE (((kind)::text = 'PLAN'::text) AND (request_key IS NOT NULL));


--
-- Name: model_usage_run_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX model_usage_run_idx ON public.model_usage USING btree (run_id, attempt_order DESC) WHERE (run_id IS NOT NULL);


--
-- Name: project_owner_updated_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX project_owner_updated_idx ON public.project USING btree (owner_id, updated_at DESC, id);


--
-- Name: project_version_run_step_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX project_version_run_step_idx ON public.project_version USING btree (run_id, step_number) WHERE (run_id IS NOT NULL);


--
-- Name: project_version_timeline_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX project_version_timeline_idx ON public.project_version USING btree (project_id, created_at DESC, id DESC);


--
-- Name: run_active_owner_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX run_active_owner_idx ON public.run USING btree (owner_id, created_at DESC, id DESC) WHERE (status = ANY (ARRAY['QUEUED'::text, 'RUNNING'::text]));


--
-- Name: run_generation_history_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX run_generation_history_idx ON public.run USING btree (owner_id, created_at DESC, id DESC) WHERE (kind = 'GENERATION'::text);


--
-- Name: edit_plan edit_plan_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.edit_plan
    ADD CONSTRAINT edit_plan_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.project(id);


--
-- Name: edit_plan edit_plan_run_fk; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.edit_plan
    ADD CONSTRAINT edit_plan_run_fk FOREIGN KEY (run_id) REFERENCES public.run(id);


--
-- Name: job job_model_usage_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.job
    ADD CONSTRAINT job_model_usage_id_fkey FOREIGN KEY (model_usage_id) REFERENCES public.model_usage(id);


--
-- Name: job job_run_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.job
    ADD CONSTRAINT job_run_id_fkey FOREIGN KEY (run_id) REFERENCES public.run(id);


--
-- Name: model_usage model_usage_run_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.model_usage
    ADD CONSTRAINT model_usage_run_id_fkey FOREIGN KEY (run_id) REFERENCES public.run(id);


--
-- Name: plan_step plan_step_plan_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.plan_step
    ADD CONSTRAINT plan_step_plan_id_fkey FOREIGN KEY (plan_id) REFERENCES public.edit_plan(id);


--
-- Name: project project_head_fk; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project
    ADD CONSTRAINT project_head_fk FOREIGN KEY (id, head_version_id) REFERENCES public.project_version(project_id, id);


--
-- Name: project_redo project_redo_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_redo
    ADD CONSTRAINT project_redo_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.project(id);


--
-- Name: project_redo project_redo_project_id_version_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_redo
    ADD CONSTRAINT project_redo_project_id_version_id_fkey FOREIGN KEY (project_id, version_id) REFERENCES public.project_version(project_id, id);


--
-- Name: project_version project_version_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_version
    ADD CONSTRAINT project_version_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.project(id);


--
-- Name: project_version project_version_project_id_previous_version_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_version
    ADD CONSTRAINT project_version_project_id_previous_version_id_fkey FOREIGN KEY (project_id, previous_version_id) REFERENCES public.project_version(project_id, id);


--
-- Name: run_event run_event_run_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.run_event
    ADD CONSTRAINT run_event_run_id_fkey FOREIGN KEY (run_id) REFERENCES public.run(id);


--
-- Name: run run_plan_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.run
    ADD CONSTRAINT run_plan_id_fkey FOREIGN KEY (plan_id) REFERENCES public.edit_plan(id);


--
-- Name: run run_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.run
    ADD CONSTRAINT run_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.project(id);


--
-- PostgreSQL database dump complete
--

-- 默认账号的归属记录
INSERT INTO public.editor_account (username) VALUES ('editor');

-- 迁移信息从应用执行全部迁移后的空库提取。
INSERT INTO public.flyway_schema_history (
    installed_rank, version, description, type, script, checksum,
    installed_by, installed_on, execution_time, success
) VALUES
    (1, '1', 'request deduplication', 'SQL', 'V1__request_deduplication.sql', -373555321, CURRENT_USER, LOCALTIMESTAMP, 0, true),
    (2, '2', 'editor', 'SQL', 'V2__editor.sql', -555902658, CURRENT_USER, LOCALTIMESTAMP, 0, true),
    (3, '3', 'editor runs', 'SQL', 'V3__editor_runs.sql', 297724784, CURRENT_USER, LOCALTIMESTAMP, 0, true),
    (4, '4', 'provider submission time', 'SQL', 'V4__provider_submission_time.sql', 1876490879, CURRENT_USER, LOCALTIMESTAMP, 0, true),
    (5, '5', 'editor accounts', 'SQL', 'V5__editor_accounts.sql', 1157607103, CURRENT_USER, LOCALTIMESTAMP, 0, true),
    (6, '6', 'editor legacy owners', 'SQL', 'V6__editor_legacy_owners.sql', 1202037239, CURRENT_USER, LOCALTIMESTAMP, 0, true),
    (7, '7', 'run history indexes', 'SQL', 'V7__run_history_indexes.sql', -1238279130, CURRENT_USER, LOCALTIMESTAMP, 0, true),
    (8, '8', 'version timeline', 'SQL', 'V8__version_timeline.sql', 398678627, CURRENT_USER, LOCALTIMESTAMP, 0, true),
    (9, '9', 'asset library', 'SQL', 'V9__asset_library.sql', -211849586, CURRENT_USER, LOCALTIMESTAMP, 0, true),
    (10, '10', 'asset storage usage', 'SQL', 'V10__asset_storage_usage.sql', 1241386687, CURRENT_USER, LOCALTIMESTAMP, 0, true),
    (11, '11', 'model usage', 'SQL', 'V11__model_usage.sql', -1080733465, CURRENT_USER, LOCALTIMESTAMP, 0, true);

COMMIT;
