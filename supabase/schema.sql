-- Current schema (initial tables and Gerbang 5.1 access rules).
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

alter table public.jobs enable row level security;
alter table public.worker_status enable row level security;
create policy anon_select_worker_status on public.worker_status for select to anon using (true);

-- Gerbang 5.1. Converge both the initial schema and the policies installed in production.
alter table public.worker_status
  add column last_start_error text,
  add column start_attempts int not null default 0,
  add column last_start_at timestamptz,
  add column worker_version text;

create index idx_jobs_terminal_finished on public.jobs (finished_at)
  where status in ('done','failed','cancelled');

create function public.request_device_id() returns text
language sql stable security invoker set search_path = '' as $$
  select value from (
    select lower(current_setting('request.headers', true)::jsonb ->> 'x-device-id') as value
  ) h where value ~ '^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$'
$$;

revoke all on function public.request_device_id() from public;
grant execute on function public.request_device_id() to anon;

revoke all on public.jobs, public.worker_status from public, anon, authenticated;
grant select on public.jobs to anon;
grant insert (id, device_id, status, model, language, original_filename, input_path)
  on public.jobs to anon;
grant update (status) on public.jobs to anon;
grant select (id, state, last_heartbeat, state_changed_at, start_attempts, last_start_error, worker_version)
  on public.worker_status to anon;
grant all on public.jobs, public.worker_status to service_role;

drop policy if exists anon_select_jobs on public.jobs;
drop policy if exists anon_insert_jobs on public.jobs;
drop policy if exists anon_update_jobs on public.jobs;
drop policy if exists anon_delete_jobs on public.jobs;
drop policy if exists anon_update_worker_status on public.worker_status;
drop policy if exists anon_update_worker_starting on public.worker_status;

create policy anon_select_jobs on public.jobs for select to anon
  using (device_id = (select public.request_device_id()));
create policy anon_insert_jobs on public.jobs for insert to anon with check (
  status = 'queued' and device_id = (select public.request_device_id())
  and model in ('default','bs_roformer_sw','htdemucs_ft','htdemucs_6s')
  and language in ('auto','en','id')
  and length(original_filename) between 1 and 255
  and input_path like device_id || '/' || id::text || '/source.%'
  and split_part(input_path,'/',3) ~ '^source\.(mp3|m4a|wav|flac|aiff|aif|ogg|opus|oga)$'
  and split_part(input_path,'/',4) = '' and right(input_path,1) <> '/'
);
create policy anon_update_jobs on public.jobs for update to anon
  using (device_id = (select public.request_device_id()) and status in ('queued','processing'))
  with check (device_id = (select public.request_device_id()) and status = 'cancelled');

create function public.stamp_job_cancel() returns trigger
language plpgsql set search_path = '' as $$
begin
  if new.status = 'cancelled' and old.status <> 'cancelled' then
    new.finished_at = now();
    new.stage = 'cancelled';
  end if;
  return new;
end
$$;
revoke all on function public.stamp_job_cancel() from public, anon, authenticated;
create trigger stamp_job_cancel before update of status on public.jobs
  for each row execute function public.stamp_job_cancel();

update storage.buckets set public = false, file_size_limit = 47185920,
  allowed_mime_types = array[
    'audio/mpeg','audio/mp3','audio/mp4','audio/m4a','audio/x-m4a','audio/wav','audio/x-wav',
    'audio/vnd.wave','audio/flac','audio/x-flac','audio/aiff','audio/x-aiff','audio/ogg','audio/opus',
    'application/ogg'
  ] where id = 'inputs';
update storage.buckets set public = false, allowed_mime_types = array['application/zip']
  where id = 'outputs';

drop policy if exists anon_insert_inputs on storage.objects;
drop policy if exists anon_upload_inputs on storage.objects;
drop policy if exists anon_select_inputs on storage.objects;
drop policy if exists anon_delete_inputs on storage.objects;
drop policy if exists anon_insert_outputs on storage.objects;
drop policy if exists anon_select_outputs on storage.objects;
drop policy if exists anon_download_outputs on storage.objects;
drop policy if exists anon_delete_outputs on storage.objects;

create policy anon_upload_inputs on storage.objects for insert to anon with check (
  bucket_id = 'inputs' and (storage.foldername(name))[1] = (select public.request_device_id())
  and array_length(storage.foldername(name), 1) = 2
  and (storage.foldername(name))[2] ~ '^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$'
  and storage.filename(name) ~ '^source\.(mp3|m4a|wav|flac|aiff|aif|ogg|opus|oga)$'
);

-- One global lease for the one production notebook. No database lock spans a network call.
create function public.claim_worker_start(p_device text) returns table (attempt_at timestamptz)
language sql volatile security invoker set search_path = '' as $$
  update public.worker_status w
  set state = 'starting', state_changed_at = now(), last_start_at = now(),
      last_start_error = null, start_attempts = w.start_attempts + 1
  where w.id = 1 and w.start_attempts < 2
    and (w.last_start_at is null or w.last_start_at < now() - interval '60 seconds')
    and (
      w.state = 'offline' or
      (w.state = 'starting' and w.state_changed_at < now() - interval '15 minutes'
        and (w.last_heartbeat is null or w.last_heartbeat < w.state_changed_at)) or
      (w.state in ('online','busy')
        and (w.last_heartbeat is null or w.last_heartbeat < now() - interval '90 seconds'))
    )
    and exists (select 1 from public.jobs j where j.device_id = p_device and j.status = 'queued')
  returning w.last_start_at
$$;
revoke all on function public.claim_worker_start(text) from public, anon, authenticated;
grant execute on function public.claim_worker_start(text) to service_role;

-- Only the worker uses this inventory; storage deletion itself must use the Storage API.
create function public.worker_cleanup_candidates() returns table (bucket text, path text)
language sql stable security invoker set search_path = '' as $$
  select o.bucket_id, o.name from storage.objects o
  where o.bucket_id in ('inputs','outputs')
    and (
      (o.bucket_id = 'inputs' and exists (
        select 1 from public.jobs j where j.input_path = o.name
        and j.status = 'cancelled' and o.name like j.device_id || '/' || j.id::text || '/source.%'
        and (j.started_at is null or j.finished_at < now() - interval '24 hours')
      ))
      or (o.created_at < now() - interval '24 hours' and not exists (
        select 1 from public.jobs j
        where (o.bucket_id = 'inputs' and j.input_path = o.name)
           or (o.bucket_id = 'outputs' and j.output_path = o.name)
      ))
    )
  limit 1000
$$;
revoke all on function public.worker_cleanup_candidates() from public, anon, authenticated;
grant execute on function public.worker_cleanup_candidates() to service_role;

-- The Storage CDN cache key does not include x-device-id. Do not expose a direct
-- read route for anon. The Edge function checks ownership before signing a URL.
-- No direct anon read/delete policy.
