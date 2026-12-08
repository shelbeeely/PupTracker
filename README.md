# Pup Tracker

Native Kotlin and Jetpack Compose Android app for shared routines, positive reinforcement, check-ins, and agreements between paired partners without cloud servers or accounts.

## Features

- **Tasks & Daily Routines**: Create one-time or recurring tasks (`daily`, `weekdays`, `weekly`, `monthly`), multi-step daily routines with streak bonuses, and optional photo or voice-note proof review.
- **Rewards & Requests**: Point ledger, starter and custom reward shop, partner request/approval flow, and praise/clicker notes.
- **Check-ins & Sealed Letters**: Green / yellow / red traffic-light check-ins with mood, needs tags, gentle automatic pause on red, 30-day dot history, and sealed letters unlocked by date or training goal completion.
- **Agreements & Training Goals**: Mutually consented rules, consequences, point deductions, self-click pricing, missed-task rules, periodic review reminders, and staged training goals.
- **Direct Encrypted Sync**: Server-free peer-to-peer pairing and sync over local Wi-Fi (NSD & 6-digit code) or across networks (ECDH + 6-digit SAS verification, UDP/TCP traversal, optional PupRelay, and encrypted mailbox snapshots), with AES-256-GCM encryption.
- **Home-Screen Widgets & Live Alerts**: Pup clicker widget, up-next task list widget, quick check-in widget, exact task/routine/check-in reminders, and optional foreground Live alerts.
- **Themes & Backups**: Berry, Lilac, Mint, and Honey cozy dark themes, custom collar/badge/avatar styling, and portable JSON backup export/import (`pup-tracker-backup-v2` and `pup-tracker-book-backup-v1`).

## Build & Test

- Compile debug APK: `./gradlew :app:assembleDebug`
- Run JVM unit tests: `./gradlew :app:testDebugUnitTest`
