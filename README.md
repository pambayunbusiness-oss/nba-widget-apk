# NBA Widget APK (Native Android)

Widget homescreen NBA native (Kotlin + XML / Jetpack) dengan feed data otomatis berbasis GitHub Actions dari endpoint publik ESPN (zona waktu **Asia/Jakarta / WIB**) serta arsip lengkap hasil pertandingan musim **2026-27**.

## Fitur Utama

1. **Data Feed Otomatis & Riwayat Musim 2026-27 (`.github/workflows/update-nba.yml`)**
   - Berjalan otomatis setiap **30 menit** dan dapat dipicu manual (`workflow_dispatch` dengan opsi `backfill`).
   - Menyimpan:
     - `schedule.json`: hingga 10 pertandingan LIVE/mendatang teratas untuk widget yang bisa diatur jumlah barisnya.
     - `season_results.json`: indeks ringan seluruh pertandingan berstatus **FINAL** musim 2026-27 (diurutkan terbaru di atas, lengkap dengan `eventId`, tanggal & jam WIB, skor akhir, dan `hasBoxScore`).
     - `history/YYYY-MM.json`: pecahan bulanan arsip pertandingan selesai agar ringan dan cepat.
     - `games/<eventId>.json`: detail lengkap (`teamStats`, `boxScore` pemain AWAY & HOME, `playByPlay` urutan terbaru) yang di-cache secara inkremental.

2. **Widget Homescreen Resizable (`NbaWidgetProvider` + `NbaWidgetListService`)**
   - Menggunakan **`RemoteViewsService` + `ListView`** yang aman di-resize & di-scroll pada launcher Infinix (XOS) maupun Android lain.
   - Sudut membulat, gradien gelap-ungu, latar luar transparan, header `NBA` + jam `WIB` live + badge jumlah laga + tombol `refresh`.
   - Jumlah baris pertandingan bisa diatur (**3, 5, 7, atau 10 laga**) lewat tab **Jadwal** di dalam APK (`SharedPreferences`).
   - Tetap menampilkan pertandingan berikutnya (LIVE/PRE) dengan sorotan hijau terang + bintang untuk tim favorit (default: `OKC`, `BOS`).

3. **Tab "Jadwal" & "Selesai (26/27)" di Dalam APK (`MainActivity`)**
   - **Jadwal**: atur tim favorit, pilih jumlah baris widget (`3 / 5 / 7 / 10`), dan lihat daftar laga berikutnya.
   - **Selesai (26/27)**: cari nama/kode tim (`OKC`, `BOS`, `LAL`, `NY`, `SA`, dll.), filter chip tim favorit, dan filter tanggal WIB (`Dari` / `Sampai` / `Reset`).
   - Tap laga selesai langsung membuka **`MatchDetailActivity`** ke tab **Box Score** pemain (dengan fallback fetch ke raw GitHub `games/<eventId>.json` bila cache lokal belum ada).
   - Dilengkapi safe-area / display cutout inset padding (`EdgeToEdgeHelper`) untuk layar ber-notch/punch-hole.

4. **Build APK Otomatis (`.github/workflows/build-apk.yml`)**
   - Terpicu lewat `workflow_dispatch` atau `release` (`published`).
   - Mengompilasi `./gradlew assembleDebug` dan mengunggah hasilnya sebagai artifact bernama **`nba-widget-apk`**.
