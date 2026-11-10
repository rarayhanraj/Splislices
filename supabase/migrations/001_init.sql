-- Migration: 001_init.sql
-- Description: Initialize jobs, worker_status, storage buckets, and minimal RLS policies

-- 1. Table: jobs
create table if not exists public.jobs (
  id uuid primary key default gen_random_uuid(),
  device_id text not null,
  status text not null check (status in ('queued','processing','done','failed','cancelled')),
  model text not null default 'default',
  language text not null default 'auto',
  original_filename text,
  input_path text not null,
  output_path text,
  stage text,
  progress int default 0,
  error text,
  created_at timestamptz default now(),
  started_at timestamptz,
  finished_at timestamptz,
  downloaded_at timestamptz
);

create index if not exists idx_jobs_status_created on public.jobs (status, created_at);
create index if not exists idx_jobs_device_id on public.jobs (device_id);

-- 2. Table: worker_status
create table if not exists public.worker_status (
  id int primary key default 1 check (id = 1),
  state text not null default 'offline' check (state in ('offline','starting','online','busy')),
  last_heartbeat timestamptz,
  current_job uuid references public.jobs(id) on delete set null,
  state_changed_at timestamptz default now()
);

insert into public.worker_status (id, state, last_heartbeat)
values (1, 'offline', null)
on conflict (id) do nothing;

-- 3. Storage buckets (inputs and outputs)
insert into storage.buckets (id, name, public)
values 
  ('inputs', 'inputs', false),
  ('outputs', 'outputs', false)
on conflict (id) do nothing;

-- 4. Row Level Security (RLS) for public.jobs
alter table public.jobs enable row level security;

create policy "anon_select_jobs"
  on public.jobs
  for select
  to anon
  using (true);

create policy "anon_insert_jobs"
  on public.jobs
  for insert
  to anon
  with check (device_id is not null);

create policy "anon_update_jobs"
  on public.jobs
  for update
  to anon
  using (true)
  with check (true);

create policy "anon_delete_jobs"
  on public.jobs
  for delete
  to anon
  using (true);

-- 5. Row Level Security (RLS) for public.worker_status
alter table public.worker_status enable row level security;

create policy "anon_select_worker_status"
  on public.worker_status
  for select
  to anon
  using (true);

create policy "anon_update_worker_status"
  on public.worker_status
  for update
  to anon
  using (true)
  with check (true);

-- 6. Storage Objects RLS policies for inputs and outputs
create policy "anon_insert_inputs"
  on storage.objects
  for insert
  to anon
  with check (bucket_id = 'inputs');

create policy "anon_select_inputs"
  on storage.objects
  for select
  to anon
  using (bucket_id = 'inputs');

create policy "anon_delete_inputs"
  on storage.objects
  for delete
  to anon
  using (bucket_id = 'inputs');

create policy "anon_insert_outputs"
  on storage.objects
  for insert
  to anon
  with check (bucket_id = 'outputs');

create policy "anon_select_outputs"
  on storage.objects
  for select
  to anon
  using (bucket_id = 'outputs');

create policy "anon_delete_outputs"
  on storage.objects
  for delete
  to anon
  using (bucket_id = 'outputs');
