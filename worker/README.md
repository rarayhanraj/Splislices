# Splislices Worker

Modul worker komputasi remote yang berjalan di lingkungan Kaggle GPU (Tesla T4) untuk memproses antrean lagu secara otomatis dan tanpa biaya (Rp0).
Worker 1.2.0 memakai pipeline 1.2.0. Whisper menentukan batas baris lirik dan timestamp kata dalam satu transkripsi; bila timestamp kata gagal validasi, lirik tetap disimpan dengan batas baris Whisper. Versi worker terlihat di header notebook dan log startup.

## Siklus Hidup & Mekanisme Kerja

1. **Inisialisasi & Pemanasan Model**:
   - Membaca kredensial Supabase dari dataset privat `/kaggle/input/splislices-config/config.json`.
   - Mengunduh / memuat bobot model (`BS-RoFormer-SW` safetensors, `BTC Large Vocabulary`, `Whisper Large-v3-Turbo`).
   - Mengubah status di tabel `public.worker_status` menjadi `online`.

2. **Heartbeat (Detak Jantung)**:
   - Worker mengirimkan detak berkala setiap **30 detik** ke `worker_status.last_heartbeat`.
   - Aplikasi mobile menganggap worker aktif jika detak lebih baru dari 90 detik.

3. **Pengambilan Job Atomik (FIFO)**:
   - Worker memeriksa tabel `public.jobs` setiap **10 detik**.
   - Pengambilan job bersifat FIFO (`order by created_at asc limit 1`) dan atomik menggunakan *Compare-and-Set*:
     `UPDATE jobs SET status = 'processing', started_at = now() WHERE id = <id> AND status = 'queued'`.

4. **Pemulihan Job Basi (Stale Job Requeue)**:
   - Job yang berstatus `processing` tanpa aktivitas lebih dari **30 menit** otomatis dikembalikan ke antrean (`status = 'queued'`) agar tidak macet jika worker crash.

5. **Ketahanan terhadap Kegagalan (Error Tolerance)**:
   - Jika suatu lagu gagal diproses (misalnya file audio korup atau format tidak didukung):
     - File input di storage `inputs` dihapus.
     - Status job ditandai `failed` beserta pesan error di kolom `error`.
     - Worker **TIDAK berhenti**: worker melanjutkan pemrosesan ke job berikutnya di antrean.

6. **Pembersihan Remote Storage**:
   - File input di bucket `inputs` dihapus segera setelah job selesai atau gagal.
   - File paket hasil di bucket `outputs` dihapus setelah diunduh oleh aplikasi klien.

7. **Mati Otomatis Saat Menganggur (Idle Shutdown)**:
   - Jika tidak ada job baru dalam antrean selama **30 menit berturut-turut**, worker mengubah statusnya menjadi `offline` dan mengakhiri sesi GPU secara rapi untuk menghemat kuota mingguan Kaggle.

---

## File dan Notebook Worker

- `worker/splislices_worker.ipynb`: Notebook produksi utama yang dieksekusi di Kaggle.
- `worker/kernel-metadata.json`: Metadata Kaggle CLI (slug: `rayhanrajhendra/splislices-worker`, GPU aktif, internet aktif, dataset `splislices-config`).
- `worker/worker_loop.py`: Modul logika loop worker produksi.
- `worker/build_production_worker_nb.py`: Skrip pembuat notebook produksi.
