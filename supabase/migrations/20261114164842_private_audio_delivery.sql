-- The Storage CDN cache key does not include x-device-id. Do not expose a direct
-- read route for anon. The Edge function checks ownership before signing a URL.
drop policy anon_select_audio on storage.objects;
drop policy anon_delete_outputs on storage.objects;

