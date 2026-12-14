# Rich Music — Android (WebView)

Aplikasi Android yang membungkus **[richmusic.vercel.app](https://richmusic.vercel.app)** dalam WebView fullscreen. Menghasilkan APK yang bisa di-install di HP Android.

## Fitur wrapper

- WebView fullscreen tanpa address bar
- Audio tetap jalan di latar belakang (autoplay diizinkan)
- Download MP3 lewat Download Manager Android (masuk folder Music, dengan notifikasi)
- Tombol Back menelusuri riwayat halaman dulu sebelum keluar
- Pull-to-refresh (tarik dari atas untuk reload)
- Cookie & localStorage tersimpan antar sesi (library tetap ada)
- Link eksternal (YouTube, Telegram, share) dibuka di browser/aplikasi asli

## Build

### Opsi 1 — GitHub Actions (tanpa install apa pun)

APK dibuild otomatis di cloud:

1. Push folder `android/` ke GitHub (sudah termasuk workflow `.github/workflows/android.yml`).
2. Buka tab **Actions** di repo → workflow **Build Android APK** → jalankan (atau terpicu otomatis saat push).
3. Setelah selesai, unduh artifact **`rich-music-debug`** atau **`rich-music-release`** — isinya file `.apk`.
4. Pindahkan APK ke HP dan install (aktifkan "Install dari sumber tidak dikenal").

### Opsi 2 — Build di komputer

Perlu **JDK 17** dan **Android SDK** (lewat Android Studio atau command-line tools).

```bash
cd android
./gradlew assembleDebug      # APK debug
./gradlew assembleRelease    # APK release (ditandatangani dengan debug key)
```

APK keluar di:
```
android/app/build/outputs/apk/debug/app-debug.apk
android/app/build/outputs/apk/release/app-release.apk
```

### Opsi 3 — Android Studio

Buka folder `android/` di Android Studio, tunggu Gradle sync, lalu **Build → Build Bundle(s)/APK(s) → Build APK(s)**.

## Catatan

- `applicationId`: `app.richmusic.webview` — ubah jika mau.
- Ganti URL target di `MainActivity.java` (`START_URL`) jika perlu.
- APK release di-sign pakai **debug key** supaya langsung bisa di-install. Untuk Play Store, buat `signingConfig` dengan keystore sendiri.
- Icon launcher memakai logo naga dari `public/icon-512.png`.
