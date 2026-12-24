# NBA Widget APK (Native Android)

Widget homescreen NBA native (Kotlin + XML / Jetpack) dengan feed data otomatis berbasis GitHub Actions dari endpoint publik ESPN (zona waktu **Asia/Jakarta / WIB**).

## Fitur Utama

1. **Data Feed Otomatis (`.github/workflows/update-nba.yml`)**
   - Berjalan otomatis setiap **30 menit** dan dapat dipicu manual (`workflow_dispatch`).
   - Mengambil jadwal harian hari ini & 1–2 hari ke depan (WIB) serta summary/boxscore/play-by-play per `eventId`.
   - Menyimpan:
     - `schedule.json`: maksimal 3 pertandingan teratas untuk widget (kode tim AWAY/HOME, URL logo, status LIVE/skor, waktu tip-off WIB, penanda tim favorit).
     - `games/<eventId>.json`: detail lengkap (`teamStats`, `boxScore` pemain AWAY & HOME, `playByPlay` urutan terbaru).
   - Dilengkapi retry/backoff dan cache/fallback aman agar file tidak pernah kosong jika request gagal atau terkena rate-limit.

2. **Widget Homescreen 4x2 (`NbaWidgetProvider` + `widget_nba.xml`)**
   - Sudut membulat, gradien gelap-ungu, latar luar transparan.
   - Header **NBA** + jam **WIB** live (`TextClock`) + tombol **refresh**.
   - Maksimal 3 baris pertandingan berbentuk pil dengan logo tim (dari cache lokal / fallback drawable bola basket).
   - Sorotan **hijau terang + bintang** untuk tim favorit (default: `OKC` dan `BOS`, tersimpan di `SharedPreferences` dan dapat diubah lewat aplikasi).
   - Sinkronisasi berkala dengan **WorkManager** (`NbaSyncWorker`).

3. **Layar Detail Pertandingan (`MatchDetailActivity`)**
   - Tap baris pertandingan di widget atau aplikasi untuk membuka 3 tab:
     - **Team Stats**: perbandingan statistik kedua tim (`Rebounds`, `Assists`, `Steals`, `Blocks`, `Turnovers`, `FG%`, `3P%`, `FT%`).
     - **Box Score**: tabel statistik pemain AWAY & HOME (`MIN`, `PTS`, `REB`, `AST`, `STL`, `BLK`, `FG`).
     - **Play-by-Play**: daftar kejadian terbaru beserta kuarter/waktu dan skor berjalan.
   - Cache JSON & logo disimpan di penyimpanan lokal aplikasi agar tetap bisa dibuka saat offline atau koneksi lambat.

4. **Build APK Otomatis (`.github/workflows/build-apk.yml`)**
   - Berjalan lewat `workflow_dispatch` atau saat `release` diterbitkan.
   - Mengompilasi `./gradlew assembleDebug` dan mengunggah hasilnya sebagai artifact bernama **`nba-widget-apk`**.

## Struktur Proyek

```text
.
├── .github/workflows/
│   ├── update-nba.yml      # Cron 30 menit update JSON feed
│   └── build-apk.yml       # Build debug APK -> artifact nba-widget-apk
├── scripts/
│   └── fetch_nba.py        # Script fetcher ESPN (Python stdlib)
├── schedule.json           # Feed ringkasan max 3 laga untuk widget
├── games/<eventId>.json    # Feed detail per laga
├── gradlew / gradle/       # Gradle wrapper lengkap
└── app/                    # Proyek Android native (Kotlin + XML)
```

## Cara Build Lokal

```bash
chmod +x ./gradlew
./gradlew assembleDebug
```

APK debug akan tersedia di `app/build/outputs/apk/debug/app-debug.apk`.
