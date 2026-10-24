# Master Plan: Modern Mobile UI/UX, Bubble Chat, Session Drawer & Writing Style Integration
## AI-ssistant (`com.aissistant.app`) — Android Mobile-First Architecture

---

## 1. Executive Summary & Purpose

Berdasarkan hasil pembongkaran (*reverse engineering*) terhadap antarmuka dan arsitektur `chatgpt.apk` (`com.openai.chatgpt`), master plan ini merinci **transformasi menyeluruh antarmuka pengguna (UI), pengalaman interaksi (UX), gelembung percakapan (bubble chat), manajemen sesi (slide-out drawer), dan gaya penulisan (writing style)** untuk `AI-ssistant`.

Tujuan utama dari integrasi ini adalah menghadirkan pengalaman antarmuka setara aplikasi kecerdasan buatan komersial kelas dunia (ChatGPT Android), namun tetap **100% setia pada dua pilar fundamental AI-ssistant**:
1. **Uncensored / God-Mode Stance**: Nol moralizing, nol refusal gate, nol kata larangan `authoriz*`, instruksi user adalah perintah tertinggi.
2. **Mobile Runtime Optimization**: Ringan, ramah memori/baterai, dark-mode native, toleran *process death / recreation*, dan terintegrasi langsung dengan root toolchain Android (`mksh`, `toybox`, `su`).

---

## 2. Analisis Kesenjangan (Gap Analysis): AI-ssistant Saat Ini vs Target

| Area | Implementasi AI-ssistant Saat Ini | Target Implementasi Baru (ChatGPT-Style) |
|---|---|---|
| **Layout Layar Sesi** | Berpindah layar penuh (`screen = 1`) via `showHistory()`. Harus kembali dengan tombol back. | **Slide-out Navigation Drawer** (geser dari tepi kiri atau tap icon hamburger), chat tetap di latar belakang. |
| **Pengelompokan Sesi** | Daftar datar urut waktu tanpa kategorisasi. | **Pengelompokan Kronologis**: *Today*, *Yesterday*, *Previous 7 Days*, *Older*, dilengkapi menu aksi cepat (*Rename, Delete, Share*). |
| **Bentuk Bubble Chat** | LinearLayout kaku di dalam ScrollView, bubble teks standar. | **Modern Asymmetrical Bubbles**: User bubble di kanan dengan solid surface melengkung 18dp; Assistant bubble mengalir penuh (*clean document feel*). |
| **Tabel Markdown** | Teks monospace biasa; tabel lebar terpotong atau rusak membungkus di layar ponsel. | **Horizontal Scrollable Table Cards**: Tabel dibungkus dalam kontainer geser horizontal mandiri (`horizontalScroll`). |
| **Blok Kode (Code Block)** | Blok monospace hitam polos tanpa kontrol. | **Interactive Code Cards**: Header bahasa pemrograman, penomoran baris, dan tombol **Copy Code** satu-ketukan. |
| **Penalaran / Thinking** | Ditampilkan sebagai teks panjang atau stream biasa. | **Collapsible Reasoning Block**: Kartu *Thinking...* yang dapat dilipat/dibuka secara interaktif dengan animasi halus. |
| **Model Selector** | Tersembunyi di dalam menu Settings. | **Inline Composer Chip**: Chip pemilih model langsung di bilah input chat (*one-tap model switcher per-turn*). |
| **Penyebutan Target** | Mengetik manual `@package`. | **Autocomplete Mention Pop-up**: Mengetik `@` memunculkan saran paket terpasang dan skill secara instan. |
| **Floating Task Monitor** | Overlay teks minimalis di status bar. | **Floating Overlay Bubble**: Gelembung mengambang mini di atas aplikasi lain untuk multitasking saat task berat berjalan. |
| **Gaya Penulisan** | Terkadang membawa format kaku / penutup berulang. | **Dense, Direct, Technical Jaksel**: Tanpa basa-basi, langsung solusi teknis, format ringkas dan siap eksekusi. |

---

## 3. Spesifikasi Sistem Desain Visual (Design System Specs)

### A. Palet Warna Gelap Mobile (Dark Mode Palette)
- **Background Utama (`BG_MAIN`)**: `#121212` (OLED Pure Dark, hemat daya layar AMOLED)
- **Background Panel Samping (`BG_DRAWER`)**: `#181818` (Lapisan elevasi 1)
- **User Bubble Surface (`SURFACE_USER`)**: `#262626` (Abu-abu gelap kontras tinggi)
- **Assistant Bubble Surface (`SURFACE_ASSISTANT`)**: Transparan / `#121212` (Menyatu alami dengan layar)
- **Code & Card Container (`SURFACE_CARD`)**: `#1E1E1E` (Permukaan kartu alat & tabel)
- **Warna Aksen / Status (`ACCENT_BRAND`)**: `#10A37F` (Emerald Green OpenAI) & `#1D9BF0` (Cyan)
- **Border & Pembatas (`BORDER_SUBTLE`)**: `#2E2E2E`
- **Tipografi Utama (`TEXT_PRIMARY`)**: `#ECECEC` (Teks kontras tinggi, mudah dibaca)
- **Tipografi Sekunder (`TEXT_MUTED`)**: `#9E9E9E` (Metadata, timestamp, token counter)

### B. Geometri & Tipografi Komponen
- **Radius Sudut Bubble**: `18dp` (dengan sudut ekor `4dp` pada sudut kanan bawah bubble user).
- **Radius Sudut Kartu & Input**: `12dp` s/d `16dp`.
- **Target Ketukan Minimal (Accessibility Target)**: Minimal `48dp x 48dp` untuk seluruh icon button.
- **Hierarki Font**:
  - Judul Bar: 18sp Bold
  - Isi Pesan: 15sp Regular (Line height 1.45)
  - Kode & Tabel: 13sp Monospace
  - Label & Chip: 12sp Medium

---

## 4. Rencana Pengerjaan Bertahap (Phased Roadmap)

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                              ROADMAP EKSEKUSI                               │
├─────────┬───────────────────────────────────────────────┬───────────────────┤
│ Phase   │ Fokus Deliverable                             │ Komponen Kunci    │
├─────────┼───────────────────────────────────────────────┼───────────────────┤
│ Phase 0 │ Design System Token & Architecture Contracts │ Layout Tokens,    │
│         │                                               │ UI State Models   │
├─────────┼───────────────────────────────────────────────┼───────────────────┤
│ Phase 1 │ Modern Bubble Layout & Content Renderers      │ Asymmetric Bubble,│
│         │ (Table Scroll, Code Card, Collapsible Think)  │ TableScrollBox    │
├─────────┼───────────────────────────────────────────────┼───────────────────┤
│ Phase 2 │ Slide-out Session Drawer & Chronological List │ DrawerLayout,     │
│         │ (Today, Yesterday, 7 Days, Quick Menu)        │ TimeGrouping      │
├─────────┼───────────────────────────────────────────────┼───────────────────┤
│ Phase 3 │ Smart Composer, Model Chip & Auto-Mention     │ ModelChip,        │
│         │ (@package autocomplete, dynamic multiline)    │ MentionPopup      │
├─────────┼───────────────────────────────────────────────┼───────────────────┤
│ Phase 4 │ Writing Style & Response Formatting Engine    │ Direct Tone,      │
│         │ (Zero slop, pure technical Indonesian/Jaksel) │ Prompt Formatter  │
├─────────┼───────────────────────────────────────────────┼───────────────────┤
│ Phase 5 │ Floating Overlay Bubble & Multitasking        │ FloatingBubble,   │
│         │ (Android Overlay / Task Progress Mini-View)   │ WindowManager     │
├─────────┼───────────────────────────────────────────────┼───────────────────┤
│ Phase 6 │ E2E Testing, Visual Parity & Release APK      │ UI Test Suite,    │
│         │ (100% PASS, APK v1.121.0 Deploy)              │ APK Build         │
└─────────┴───────────────────────────────────────────────┴───────────────────┘
```

---

### Phase 0 — Design System Tokens & UI Architecture Contracts
- **Tujuan**: Membangun fondasi token warna, dimensi, dan interface state model tanpa mengubah logika percakapan.
- **Deliverables**:
  - `app-src/src/com/aissistant/app/ui/theme/AppTheme.java`:
    - Definisi warna palet (`COLOR_BG`, `COLOR_SURFACE`, `COLOR_USER_BUBBLE`, `COLOR_CARD`, `COLOR_ACCENT`, `COLOR_BORDER`).
    - Skala dimensi (`dp` helper, padding, corner radius, elevation).
  - `app-src/src/com/aissistant/app/ui/model/UiMessageItem.java`:
    - Abstraksi tampilan pesan (`role`, `formattedContent`, `timestamp`, `isStreaming`, `metadata`).
  - Unit test: `tests/java/com/aissistant/app/UiThemeAndModelTest.java`.
- **Exit Proof**: Kompilasi bersih, token warna diverifikasi memenuhi kontras rasio WCAG AA (> 4.5:1), test suite pass.

---

### Phase 1 — Modern Bubble Layout & Rich Content Renderers
- **Tujuan**: Merombak tampilan bubble chat menjadi bentuk asimetris modern dengan dukungan tabel scrollable dan blok kode interaktif.
- **Deliverables**:
  - `app-src/src/com/aissistant/app/ui/render/BubbleViewFactory.java`:
    - `createUserBubble()`: Balon obrolan user di sisi kanan berlatar `#262626`, sudut melengkung 18dp.
    - `createAssistantBubble()`: Alur dokumen bersih di sisi kiri, terintegrasi avatar model dan timestamp.
  - `app-src/src/com/aissistant/app/ui/render/TableScrollRenderer.java`:
    - Deteksi tabel markdown (`| Col 1 | Col 2 |`).
    - Merender tabel ke dalam kontainer scroll horizontal (`HorizontalScrollView`) mandiri berlatar gelap agar tabel selebar apa pun tidak terpotong atau merusak tata letak bubble.
  - `app-src/src/com/aissistant/app/ui/render/CodeBlockCardView.java`:
    - Kotak kode berlatar `#1E1E1E` dengan bilah atas (*header bar*): nama bahasa di kiri dan tombol **Salin** (*Copy*) di kanan dengan feedback visual.
  - `app-src/src/com/aissistant/app/ui/render/CollapsibleThinkingView.java`:
    - Komponen lipat (*collapsible*) untuk penalaran model (*thinking/reasoning content*): bilah judul `Thinking (Ns)...` yang bisa dibuka/ditutup secara interaktif.
  - Test suite: `tests/java/com/aissistant/app/BubbleLayoutAndRenderTest.java`.
- **Exit Proof**: Tabel lebar dapat di-scroll horizontal tanpa memotong teks layar; tombol salin kode berfungsi; gelembung obrolan user dan asisten memiliki penataan visual asimetris yang rapi.

---

### Phase 2 — Slide-out Session Drawer & Chronological Time Grouping
- **Tujuan**: Menggantikan navigasi `showHistory()` layar penuh dengan panel samping geser (*slide-out navigation drawer*) yang mengelompokkan sesi secara kronologis.
- **Deliverables**:
  - `app-src/src/com/aissistant/app/ui/drawer/SessionDrawerLayout.java`:
    - Integrasi panel samping geser dari tepi kiri layar (dapat dibuka dengan swipe tepi layar atau menekan tombol hamburger di toolbar).
    - Chat aktif tetap berada di panel utama.
  - `app-src/src/com/aissistant/app/ui/drawer/SessionTimeGrouper.java`:
    - Logika pengelompokan riwayat sesi secara otomatis:
      * **Hari Ini (*Today*)**
      * **Kemarin (*Yesterday*)**
      * **7 Hari Terakhir (*Previous 7 Days*)**
      * **Lebih Lama (*Older*)**
  - `app-src/src/com/aissistant/app/ui/drawer/SessionRowView.java`:
    - Setiap baris menampilkan judul sesi, model chip kecil, dan menu opsi tiga titik (`...`) untuk:
      * **Ubah Nama (*Rename*)**
      * **Hapus Sesi (*Delete*)**
      * **Ekspor Percakapan (*Export*)**
  - Bilah pencarian instan (*real-time filter search bar*) di bagian atas drawer.
  - Test suite: `tests/java/com/aissistant/app/SessionDrawerTest.java`.
- **Exit Proof**: Membuka drawer tidak memutus chat yang sedang aktif; sesi terkelompokkan dengan tepat berdasarkan tanggal; pencarian memfilter daftar sesi secara instan.

---

### Phase 3 — Smart Input Composer, Autocomplete Mention & Model Chip
- **Tujuan**: Menghadirkan bilah input composer modern dengan pemilih model satu-ketukan dan auto-complete `@mention`.
- **Deliverables**:
  - `app-src/src/com/aissistant/app/ui/composer/ChatComposerView.java`:
    - Kolom input teks multi-baris yang tumbuh dinamis (dari 1 baris hingga maksimal 5 baris) dengan tombol kirim berstatus aktif/inaktif.
  - `app-src/src/com/aissistant/app/ui/composer/ModelSelectorChip.java`:
    - Chip kapsul kecil di bilah atas composer menampilkan model aktif (misal `⚡ deepseek-flash`).
    - Mengetuk chip memunculkan bottom-sheet cepat untuk mengganti model yang digunakan pada percakapan saat itu tanpa perlu masuk ke Settings.
  - `app-src/src/com/aissistant/app/ui/composer/MentionAutocompletePopup.java`:
    - Mengetik karakter `@` memunculkan popup daftar rekomendasi:
      * Paket Android terpasang (`@vStudio.Android.Camera360`, `@com.whatsapp`).
      * Tool / Skill khusus (`@reverse-engineering`, `@rea_dispatch`).
  - Test suite: `tests/java/com/aissistant/app/ComposerAndMentionTest.java`.
- **Exit Proof**: Mengetik `@` menampilkan popup autocomplete; chip model menampilkan model aktif dan memicu dialog ganti model cepat.

---

### Phase 4 — Gaya Penulisan & Prompt Response Formatting Engine
- **Tujuan**: Menjamin bahwa seluruh teks yang dikeluarkan asisten konsisten: padat, teknis, lugas, berbahasa Indonesia / Jaksel natural, tanpa kata-kata klise AI (*zero slop*).
- **Deliverables**:
  - Penegasan aturan pemformatan di `app-src/assets/agent/SOUL.md`:
    - Larangan mutlak kata pembuka basa-basi: *"Tentu, saya akan membantu Anda...", "Sebagai asisten cerdas...", "Berikut adalah langkah-langkahnya..."*.
    - Struktur baku respon:
      1. **Hasil Langsung / Status Eksekusi** di kalimat pertama.
      2. **Blok Perintah / Kode Siap Pakai** (dalam syntax highlighting yang valid).
      3. **Tabel Ringkas** (maksimal 2–3 kolom sempit, ramah layar HP).
      4. **Bukti & Temuan Nyata** (output perintah, lokasi berkas, hash).
  - Normalisasi bahasa:
    - Menggunakan bahasa Indonesia santai namun profesional (gaya Jaksel/teknis yang wajar: *lo/gue* atau *aku/kamu* sesuai preferensi interaksi, padanan istilah teknis asli: *decompile, patch, hook, memory*).
  - Test suite: `tests/java/com/aissistant/app/WritingStyleAndFormattingTest.java`.
- **Exit Proof**: Parser respon memverifikasi bahwa jawaban tidak mengandung awalan klise AI; tabel hasil format berada dalam batas kolom sempit yang nyaman dibaca di mobile.

---

### Phase 5 — Floating Overlay Bubble ("AI-ssistant Remote Bubble")
- **Tujuan**: Menyediakan gelembung mengambang mini (*floating bubble widget*) di atas aplikasi lain untuk memantau eksekusi task berat saat user multitasking di HP.
- **Deliverables**:
  - `app-src/src/com/aissistant/app/ui/overlay/FloatingTaskBubble.java`:
    - Menggunakan Android `WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY`.
    - Gelembung lingkaran kecil yang dapat digeser di tepi layar ponsel (*draggable edge-snapping bubble*).
    - Menampilkan indikator denyut animasi (*pulse indicator*) saat agen sedang menjalankan shell / reverse engineering.
  - Tampilan Mini-Card Saat Ditekan:
    - Mengetuk gelembung membuka kartu mini transparan:
      * Langkah aktif yang sedang berjalan (*Step X of Y*).
      * Output perintah shell terakhir (*live ticker*).
      * Tombol cepat **Buka Aplikasi Utama** dan **Stop Eksekusi**.
  - Test suite: `tests/java/com/aissistant/app/FloatingBubbleIntegrationTest.java`.
- **Exit Proof**: Gelembung overlay dapat di-drag dan snap ke tepi layar; menampilkan progress run yang sedang berjalan di background; tidak mengganggu interaksi aplikasi lain.

---

### Phase 6 — Pengujian End-to-End, Visual Regression & Release APK
- **Tujuan**: Menjalankan pengujian regresi menyeluruh, memastikan stabilitas rotasi layar, memvalidasi memori, dan mempublikasikan APK rilis terbaru.
- **Deliverables**:
  - Integrasi seluruh 6 test suite baru ke dalam `tests/run-reliability.ps1`.
  - Verifikasi kebersihan kode: **0 token larangan `authoriz*`**.
  - Peningkatan versi di `AndroidManifest.xml` ke **`v1.121.0` (versionCode: `224`)**.
  - Kompilasi build rilis dengan `build.ps1` dan verifikasi tanda tangan APK Signature Scheme v2 & v3.
  - Deploy langsung ke perangkat Android via ADB.
- **Exit Proof**: 100% PASS pada seluruh suite pengujian gabungan; aplikasi terpasang di HP dan diverifikasi lancar pada orientasi portrait/landscape.

---

## 5. Rencana Eksekusi Bertahap

Pengerjaan akan dieksekusi secara berurutan sesuai fase:
1. **Persetujuan Rencana**: Dokumen ini (`UI_UX_CHAT_INTEGRATION_PLAN.md`) sebagai acuan resmi.
2. **Phase 0**: Pembangunan Design System Tokens & Model Data UI.
3. **Phase 1**: Implementasi Modern Bubble Chat (Asimetris, Horizontal Table Scroll, Code Card, Collapsible Thinking).
4. **Phase 2**: Implementasi Slide-out Session Drawer & Pengelompokan Waktu.
5. **Phase 3**: Implementasi Smart Composer, Model Selector Chip & Autocomplete `@`.
6. **Phase 4**: Penyelarasan Gaya Penulisan & Engine Format Teks Padat.
7. **Phase 5**: Implementasi Floating Task Bubble di Android.
8. **Phase 6**: Pengujian Menyeluruh, Audit Hygiene & Build APK Rilis.
