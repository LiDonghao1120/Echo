<p align="center">
  <img src="docs/assets/icon.png" width="96" height="96" alt="Echo icon">
</p>

<h1 align="center">Echo</h1>

<p align="center">
  <b>A local music player that learns from what you actually play.</b><br>
  Daily mixes from your own library. Listening reports. Never online.
</p>

<p align="center">
  <b>English</b> · <a href="README.zh-CN.md">简体中文</a>
</p>

<p align="center">
  <a href="https://github.com/LiDonghao1120/Echo/releases/latest"><img src="https://img.shields.io/github/v/release/LiDonghao1120/Echo?style=flat-square&color=ff5a28&labelColor=111111&label=release" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-ff5a28?style=flat-square&labelColor=111111" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-ff5a28?style=flat-square&labelColor=111111" alt="Kotlin · Jetpack Compose">
  <img src="https://img.shields.io/badge/network-none-f1ece2?style=flat-square&labelColor=111111" alt="No network access">
</p>

<p align="center">
  <img src="docs/assets/en/hero.png" alt="Echo screens" width="100%">
</p>

---

## Why Echo

Echo (回响, "echo") is for people who keep their music as files. It plays what's on your phone and nothing else, and it gets better the more you listen:

- **Local by design.** No account, no streaming, no internet permission. Your files, your playlists and your listening history stay on the device.
- **Personal, not generic.** Recommendations and reports are built from what you play on this phone, not from what everyone else is playing.
- **A look of its own.** The design is built around 回, a square inside a square, like a sound coming back. Ink, paper and vermilion, set in Anton and Space Grotesk.

## Features

### Mixes from your own library
- **Daily Mix**: 30 songs a day in four parts: songs you love or have liked but haven't heard for two days, songs close to what you've played this week, old favourites gone quiet for a month, and a few unplayed songs that fit your taste. At most three songs per artist and two per album, with similar songs placed next to each other. It stays the same all day and changes the next morning, always led by what you like rather than chance.
- **What counts**: playing a song through, coming back to it and picking it yourself all count for it; skipping it within seconds counts against it, and songs you keep skipping are left out for a while. Liked songs count most. "Played together" comes from your own sessions (songs you play one after another). It is all worked out on the phone, offline.
- **Made for You** says on every card why it's there: artist radio ("Because you play X a lot": that artist's songs you like best, then artists you play alongside them), song radio ("Picks up where you left off"), Liked Mix, Old Favorites, a time-of-day mix, Just Added (unplayed songs ranked by your taste) and genre mixes only when the genre tag means something. Mixes that would repeat each other are dropped.
- Recently played, most played, top artists and recently added, all at a glance.

### Artist pages, your way
- A full-bleed poster with parallax and the artist's wordmark on top. As you scroll, the wordmark shrinks into the top bar.
- Set a **poster** and a transparent PNG **wordmark** for any artist, from the photo picker or from files.
- **Batch import**: choose a folder and Echo matches images to artists by filename. `Artist_Name.png` becomes the wordmark and `Artist_Name_poster.jpg` the poster.
- **Artwork library** (Settings → Artist art → Artwork library): keep wordmarks and posters for artists you haven't added music for yet. Add many at once from the photo picker or Files; PNG transparency is kept. Echo copies each image into its own storage, so you can delete the originals. Names come from the file name (`Nova_Lark_logo.png` → Nova Lark) and can be edited, each image is a logo or a poster, and images whose artist is already in your music are marked. Search works with pinyin too.
- **Choose from the library** on any artist page, next to Photos and Files: images with the artist's name come first. The artist gets its own copy, so deleting the library image later changes nothing.
- **Fill in automatically** (on by default): an artist without a logo or poster gets the library image with its name, now or whenever a scan brings the artist in. Art you set yourself is never replaced, and a logo you remove isn't put back.
- **Keep artist page picks in the library** (on by default): a logo or poster you set on an artist page from Photos or Files is saved to the library under the artist's name. Images are compared by their file and by how they look once decoded, so the same picture is never added twice, even after re-compression or trimming. After updating, art you set earlier is added once in the background.
- Artists without a wordmark get their name set in large type.
- Posters and wordmarks also appear on Home, in the artist grid, in search and in your listening report.

### Listening report
- Pick **Today, this week, this month, this year or all time**; the page opens on Today. See total listening time and how it compares with the same point in the previous period (yesterday at this time, last week so far…), plus plays, songs, artists and an activity strip.
- Chapters: the period as columns (today by hour, the week and month by day, the year by month), your daily rhythm on a 24-hour dial, your week, top artists, songs on repeat, the album shelf, a genre spectrum, and habits such as streaks and completion rate. Today skips the dial, since its columns already show the hours.
- A play counts after 10 seconds. Reaching 85% or moving on to the next track naturally counts as a full listen.

### Now Playing
- Colours taken from the album art, a large title and a waveform-style scrubber.
- The mini player expands into Now Playing with a shared-element transition.
- **Reorder the queue by dragging**: hold a track, or grab its handle, and move it; the list scrolls on its own near the edges and the other tracks slide out of the way. Swipe a track away or move it up next.
- **Play next** and **Add to queue** are available from any song's menu. With shuffle on, Play next still plays right after the current song, and the shuffled order is kept when the app restarts.
- **Sleep timer**: 15, 30, 45, 60 or 90 minutes, any length you dial in, or the end of the current song. The countdown shows in Now Playing, the volume fades out over the last 30 seconds, and the timer keeps running with the app closed.

### Lyrics
- **Synced LRC lyrics** that scroll with the song. Tap a line to jump to it.
- **Word-by-word lyrics**: the current line fills glyph by glyph with a soft cream-to-vermilion wipe, and the word being sung lifts with a glow. Real word timing is used when the file has it (enhanced LRC `<mm:ss.xx>` tags, the inline `[mm:ss.xx]word` form, QRC/KRC word stamps, Apple Music style `.ttml`); other lines are paced by syllable across the line. Switch between line and word mode in the lyrics view or in Settings.
- Echo looks for a `.ttml` or `.lrc` file next to the song, then in a lyrics folder you choose, then for lyrics embedded in the file:
  - MP3: ID3 `USLT` and synced `SYLT` (converted to timed lines, word by word when the file stores syllables), including ID3v2.2 and unsynchronised tags
  - M4A / MP4 / ALAC: the `©lyr` atom, including Apple Music style TTML
  - FLAC, Ogg Vorbis and Opus: `LYRICS`, `UNSYNCEDLYRICS` and `SYNCEDLYRICS` comments
  - WAV and AIFF: the ID3 chunk

  Only the tags are read, never the whole file, and timed lyrics win over plain text when a file has both.
- **Bilingual lyrics**: the translation sits under the original line. Lines with the same timestamp, `/`-separated pairs and "original translation" lines (English, Japanese, Korean, mixed Japanese and English, German…, followed by the Chinese) are all recognised.
- "Title - Artist" credit lines at the top of a file stay as one line instead of being split as a translation.
- **Timing offset per song**: nudge lyrics earlier or later in 0.1-second steps from the lyrics view. The offset is saved for that song.
- **Pick a lyric file** (`.lrc`, `.ttml` or `.txt`) for any song. It is kept with the song, follows it if the file moves, and is included in backups.
- Handles multiple timestamps and offsets, and detects UTF-8 and GB18030 encodings.
- Optionally keeps the screen on while lyrics are showing.

### Your library
- Songs (sort by title, artist, album, date added or duration), albums, artists, genres, folders, playlists and favourites.
- **Pinyin search**: find Chinese titles, artists and albums by full pinyin, initials or a mix with characters (`wenyu`, `wy`, `温y`), all offline. Common polyphonic characters match either reading.
- An **A–Z index** on the song and artist lists, sorted by pinyin with Latin names alongside. Drag along it to jump between letters.
- Tracks with several artists (`/`, `、`, `;`, `&`, `feat.`) show up under each of them.
- If Android doesn't report genres, Echo reads them from the file tags.
- **Plays APE and WMA** (Monkey's Audio 3.80–3.99; WMA 1, 2, Pro and Lossless), which Android itself can't decode, with seeking, ReplayGain, effects and crossfade like any other file. Echo reads them with its own extractors and a small FFmpeg build that has only these decoders (arm64 phones).
- Reads tags Android leaves out: **APEv2** (Monkey's Audio, and MP3 files tagged that way) and **WMA/ASF** metadata, including cover art.
- Opens straight to your library: the last scan is kept on the device and changes are picked up in the background.
- **New and edited songs show up on their own**, no rescan needed: Android's media index is watched while the app is open, and added folders are checked when you come back to Echo (a quick look each time, a full pass every few hours). Tags or lyrics you fix in another app are picked up too. Nothing runs while Echo is in the background.
- **Scan folders**: add folders with the system picker, including ones Android's media index skips, and include or exclude any folder on the device. Ignore tracks shorter than a set length. Duplicates are removed.
- Favourites, playlists and listening history follow your files: they are tied to each file's path, and a song that was moved or renamed is found again by its tags.
- **Log to JiWei**: with the JiWei journal app installed, a song's long-press menu gets “Log to JiWei…”, which adds “听：title — artist” to today's diary there once you confirm it in JiWei. Without JiWei the row isn't shown.

### Backup and diagnostics
- **Backup**: export favourites, playlists, listening history, settings, scan folder rules, lyric offsets and picked lyric files, artist posters and wordmarks, and the artwork library to one file you save wherever you like. When importing, choose to merge with what's on the phone or replace it.
- **Diagnostic log**: Echo keeps a small log on the device (playback recovery, scan times, errors and crashes) that you can save from Settings and attach to a bug report. It is never sent anywhere.

### Sound
- **Equalizer** with ten presets and a custom curve you drag by hand. Presets are defined on octave bands and fitted to however many bands the phone offers.
- **Bass boost** on phones that support it.
- **ReplayGain**: even out loudness by track or by album from `REPLAYGAIN_*` tags (ID3, Vorbis comments, MP4, Opus R128), with a preamp and clipping prevention. Gapless albums stay gapless.
- **Fades**: a short fade in and out on play, pause and skip, which you can turn off.
- **Crossfade**: off by default. Turn it on and each song fades out as the next fades in, over 1–12 seconds (5 by default), with equal-power curves so the loudness holds steady. When both songs are loud where they overlap, both are turned down a little for those seconds so the mix doesn't clip. Consecutive tracks of one album still play gapless unless you say otherwise, and pressing next during a fade just finishes it.
- Settings → Audio effects, or from the menu in Now Playing.

### Home screen widget
- Cover, title, artist and previous / play / next, in the same ink, paper and vermilion. Resizes from a single row to a two-row card and follows light and dark mode.
- Keeps showing the last song after the app is closed or the phone restarts; tap play to pick the queue up where it stopped.

### Playback
- Media3 ExoPlayer in a background service, with controls in the notification, on the lock screen and on Bluetooth or wired headsets.
- Pauses when headphones are unplugged and respects audio focus.
- **Android Auto and cars with Android built in**: browse Home (Daily Mix, recently played, liked songs), albums, artists and playlists on the car's screen, search by voice or keyboard, and pick a song to play its whole list from there. Album art is shared only with the car's media app.
- Your queue and position are restored after a restart.
- If a track stalls or fails to decode, Echo restarts it where it stopped, and skips it if it keeps failing.
- Dark, light or follow the system.

### English and Simplified Chinese
- The whole interface is written for both languages, from the listening report to the widget and the notification, with proper plurals and dates (“1 song”, “Tuesday, October 27”).
- Echo follows your phone's language; on a phone set to any other language it shows Simplified Chinese. To choose, go to Settings → Language: Follow system, 简体中文 or English. On Android 13 and later you can also set it in the system's per-app language settings.
- Switching applies right away and doesn't stop the music.

## Screenshots

<p align="center">
  <img src="docs/assets/en/home.png" width="30%" alt="Home">
  <img src="docs/assets/en/daily-mix.png" width="30%" alt="Daily Mix">
  <img src="docs/assets/en/artist.png" width="30%" alt="Artist page">
</p>
<p align="center">
  <img src="docs/assets/en/lyrics.png" width="30%" alt="Lyrics">
  <img src="docs/assets/en/stats.png" width="30%" alt="Listening report">
  <img src="docs/assets/en/library.png" width="30%" alt="Library">
</p>

<p align="center"><sub>Artists, albums and artwork in the screenshots are fictional samples.</sub></p>

## Download

Get the latest APK from **[Releases](https://github.com/LiDonghao1120/Echo/releases/latest)**.

- Requires Android 8.0 (API 26) or later on a 64-bit (arm64) phone.
- Every release is signed with the same key, so you can install over an older version and keep your history, playlists and artist art.
- The interface is in English and Simplified Chinese.

## Privacy

Echo has no internet permission, so it cannot send anything anywhere. It reads the audio files on your device and keeps its own data (listening history, playlists, favourites, artist posters and wordmarks, the artwork library) in app storage. Nothing leaves your phone unless you export a backup or a diagnostic log yourself, or Android's own device backup is turned on, in which case the database is included like any other app's.

## Building from source

```bash
git clone https://github.com/LiDonghao1120/Echo.git
cd Echo
./gradlew :app:assembleRelease
```

You need JDK 17+ and the Android SDK (compileSdk 36, minSdk 26). Without a release keystore the build falls back to debug signing. Unit tests run with `./gradlew :app:testDebugUnitTest`, and `./gradlew :app:recordRoborazziDebug` renders the screenshots. Every push to `main` is built by GitHub Actions; pushing a `v*` tag publishes a release.

### Tech stack

Kotlin · Jetpack Compose · Material 3 · Media3 (ExoPlayer, MediaSession) · Room · DataStore · Coil · AndroidX Palette · Robolectric + Roborazzi screenshot tests

Fonts: [Anton](https://github.com/googlefonts/AntonFont) and [Space Grotesk](https://github.com/floriankarsten/space-grotesk), under the SIL Open Font License. Pinyin readings come from [pinyin-data](https://github.com/mozillazg/pinyin-data) (MIT), packed by `tools/gen_pinyin.py`. APE and WMA are decoded by [FFmpeg](https://ffmpeg.org) 7.1.1 under the LGPL 2.1+, built by `ffmpeg/build.sh` with only those decoders (see [ffmpeg/LICENSE-NOTICE.md](ffmpeg/LICENSE-NOTICE.md)); building it needs the Android NDK, and a build without it simply can't play those two formats. See [licenses/](licenses).

---

<p align="center"><sub>Made for the music you actually own.</sub></p>
