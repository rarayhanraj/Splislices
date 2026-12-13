# Supabase Splislices

Terapkan migrasi sesuai urutan; jangan mengulang `001_init.sql` pada project yang sudah disiapkan.
`schema.sql` menunjukkan skema akhir. Bucket privat menerima input audio sampai 45 MiB,
dengan nama `<device_uuid>/<job_uuid>/source.<ext>`. Paket berada di
`<device_uuid>/<job_uuid>/result.stempack.zip`.

Kunci publishable memberikan akses anon. Header `x-device-id` membatasi job serta prefix unggahan.
Anggap UUID perangkat sebagai kredensial; ini tidak memberikan identitas pengguna atau perlindungan
jika UUID bocor. Akses baca langsung ditutup karena cache Storage tidak membedakan header itu.
Edge memeriksa kepemilikan dan memberikan tautan paket bertanda tangan selama 60 detik.
Edge juga menangani acknowledgement, penghapusan hasil setelah diakui, serta pembersihan input yang
dibatalkan atau dihapus. Semua jalur mutasi memeriksa perangkat.

## Menyiapkan fungsi Edge

1. Jalankan `python worker/build_production_worker_nb.py` dari root.
2. Deploy `start-worker` melalui Supabase MCP atau CLI. Fungsi memeriksa kunci publishable dari lingkungan
   project; konfigurasi `verify_jwt = false` diperlukan untuk kunci publishable.
3. Masukkan `KAGGLE_API_TOKEN` lewat **Edge Functions → Secrets** atau CLI `supabase secrets set --env-file ...`
   dengan izin `edge_functions_secrets_write`. Jangan gunakan token sebagai argumen shell, simpan di repo,
   atau tambahkan ke konfigurasi Android.
4. Jika secret belum disetel, penyalaan mengembalikan `not_configured`. Start manual dari Kaggle tetap tersedia.
   Setelah dua kegagalan per siklus, pemilik dapat menjalankan notebook manual; heartbeat berikutnya
   mereset hitungan.

Uji integrasi dari root proyek dengan `PYTHONPATH` menunjuk root dan konfigurasi lokal di `.env`:

```bash
python supabase/test_gate51.py rls
python supabase/test_gate51.py worker
python supabase/test_gate51.py edge
```

Skrip menciptakan fixture sintetis dengan UUID unik, lalu menghapus fixture miliknya. Mode worker
membutuhkan sesi worker aktif; mode edge dijalankan ketika produksi offline dan kernel tidak antre.
Lihat [deploy](https://supabase.com/docs/guides/functions/deploy), [secret](https://supabase.com/docs/guides/functions/secrets),
dan [autentikasi Kaggle](https://www.kaggle.com/docs/api).
