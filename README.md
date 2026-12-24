# NBA Widget APK (Native Android)

Widget homescreen NBA native (Kotlin + XML / Jetpack) dengan feed data otomatis berbasis GitHub Actions dari endpoint publik ESPN (zona waktu **Asia/Jakarta / WIB**), arsip lengkap hasil pertandingan musim **2026-27**, jadwal mendatang penuh, status **Playoff**, **Odds**, dan **Box Score** sortir 2 arah.

## Fitur Utama

1. **Data Feed Otomatis, Jadwal Penuh, Playoff & Odds (`.github/workflows/update-nba.yml`)**
   - Berjalan otomatis setiap **30 menit** dan dapat dipicu manual (`workflow_dispatch` dengan opsi `backfill` dan `full_schedule`).
   - Menyimpan:
     - `schedule.json`: **seluruh** pertandingan LIVE & mendatang musim regular season (tanpa dipotong 3/5/10 laga), diurutkan **ascending** berdasarkan epoch/timestamp UTC ke **WIB**, lengkap dengan array `playoffs` (otomatis terisi saat ESPN merilis Play-In/Playoff).
     - `season_results.json`: indeks ringan seluruh pertandingan berstatus **FINAL** musim 2026-27 (terbaru di atas).
     - `history/YYYY-MM.json`: pecahan bulanan arsip pertandingan selesai.
     - `games/<eventId>.json`: detail lengkap (`teamStats`, `boxScore`, `playByPlay`, dan `odds`: provider, spread/handicap, moneyline AWAY/HOME, over/under total; bernilai `null` aman bila belum tersedia).

2. **Match Detail 4 Tab (`MatchDetailActivity`)**
   - Urutan tab tepat: **Team Stats** | **Box Score** | **Play-by-Play** | **Odds**.
   - **Box Score Sortir 2 Arah**: header kolom `MIN`, `PTS`, `REB`, `AST`, `STL`, dan `BLK` bisa diklik untuk toggle **DESC (`▼`)** dan **ASC (`▲`)**, mendukung parsing durasi `"34:12"`, menempatkan `DNP`/`-` di bawah, dan menyimpan state sortir secara terpisah untuk tab **AWAY** dan **HOME**.
   - **Odds**: menampilkan kartu perbandingan spread/handicap, moneyline kedua tim, dan over/under total; bila data kosong akan menampilkan pesan `"Odds belum tersedia untuk laga ini"` tanpa crash.
   - Safe-area header & cutout insets (`EdgeToEdgeHelper`) mencegah header tertindih notch/punch-hole **Infinix XOS**.

3. **Tab Jadwal, Playoff & Selesai (26/27) (`MainActivity`)**
   - **Jadwal**: menampilkan **semua** pertandingan mendatang yang tersedia di feed, dikelompokkan per hari (`Hari • DD/MM/YY`), jam `HH:mm` di kiri, `AWAY` di atas dan `@ HOME` di bawah lengkap dengan logo tim.
   - **Playoff**: otomatis menampilkan laga Playoff / Play-In saat tersedia di ESPN, atau menampilkan status `"Jadwal Playoff menyusul sesuai data resmi NBA"` bila belum ada.
   - **Selesai (26/27)**: pencarian nama/kode tim, chip filter favorit, dan filter rentang tanggal WIB (`Dari` / `Sampai` / `Reset`).

4. **Tim Favorit Tanpa Default & Widget Homescreen Resizable (`NbaWidgetProvider` + `NbaWidgetListService`)**
   - Saat instalasi baru, daftar tim favorit **kosong** (tidak ada hardcoded `OKC`/`BOS`). Pengguna memilih sendiri lewat tombol bintang **`★`** pada daftar jadwal (atau menu `Atur ▾`), tersimpan di `SharedPreferences`.
   - Widget homescreen menampilkan pertandingan berikutnya (**3, 5, 7, 10, atau 15 laga** sesuai pengaturan) secara **kronologis WIB** dan hanya menyorot tim yang ditandai bintang oleh pengguna.

5. **Logo APK Baru (Adaptive Icon Safe untuk Infinix XOS)**
   - Saat ini repository menyertakan logo placeholder di `assets/app_icon.png` dan seluruh mipmap (`mdpi`, `hdpi`, `xhdpi`, `xxhdpi`, `xxxhdpi`) serta adaptive icon berlatar gelap **`#0B0B0F`** dengan margin safe-zone **62%** agar tidak terpotong oleh mask Infinix XOS.
   - **Cara mengganti logo APK:**
     1. Unggah/timpa logo Anda ke `assets/app_icon.jpg` (atau `assets/app_icon.png`).
     2. Jalankan:
        ```bash
        python3 scripts/generate_app_icons.py
        # atau langsung dari path/URL:
        python3 scripts/generate_app_icons.py --source https://raw.githubusercontent.com/<user>/<repo>/main/assets/app_icon.jpg
        ```
     3. Commit perubahan mipmap dan rebuild APK melalui workflow **Build NBA Widget APK**.

6. **Build APK Otomatis (`.github/workflows/build-apk.yml`)**
   - Terpicu lewat `workflow_dispatch` atau `release` (`published`).
   - Menjalankan `./gradlew assembleDebug` dan mengunggah artifact **`nba-widget-apk`**.
