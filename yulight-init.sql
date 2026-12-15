-- 郁光图片编辑器 PostgreSQL 17 初始化脚本
-- 在已创建的空 yulight 数据库中运行。文件编码为 UTF-8。
-- 包含项目 V1 至 V4 的结构及 Flyway 迁移记录。业务表初始为空。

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
    CONSTRAINT asset_height_check CHECK ((height > 0)),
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
    provider_started_at timestamp with time zone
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
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL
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
    created_at timestamp with time zone DEFAULT now() NOT NULL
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
-- Data for Name: asset; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: edit_plan; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: flyway_schema_history; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) VALUES (1, '1', 'request deduplication', 'SQL', 'V1__request_deduplication.sql', -373555321, 'yulight_export', '2026-12-11 14:33:38.353333', 12, true);
INSERT INTO public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) VALUES (2, '2', 'editor', 'SQL', 'V2__editor.sql', -555902658, 'yulight_export', '2026-12-11 14:33:38.424387', 24, true);
INSERT INTO public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) VALUES (3, '3', 'editor runs', 'SQL', 'V3__editor_runs.sql', 297724784, 'yulight_export', '2026-12-11 14:33:38.481554', 37, true);
INSERT INTO public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) VALUES (4, '4', 'provider submission time', 'SQL', 'V4__provider_submission_time.sql', 1876490879, 'yulight_export', '2026-12-11 14:33:38.535071', 3, true);


--
-- Data for Name: job; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: plan_step; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: project; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: project_redo; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: project_version; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: request_deduplication; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: run; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: run_event; Type: TABLE DATA; Schema: public; Owner: -
--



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
-- Name: flyway_schema_history_s_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success);


--
-- Name: job_dispatch; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX job_dispatch ON public.job USING btree (available_at) WHERE (status = ANY (ARRAY['QUEUED'::text, 'RUNNING'::text]));


--
-- Name: project_owner_updated_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX project_owner_updated_idx ON public.project USING btree (owner_id, updated_at DESC, id);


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
-- Name: job job_run_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.job
    ADD CONSTRAINT job_run_id_fkey FOREIGN KEY (run_id) REFERENCES public.run(id);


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



COMMIT;
