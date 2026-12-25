# RR Count — Android

Native Android application (Kotlin + Jetpack Compose). It does not embed or open the old website and does not require network access at runtime.

## Build

GitHub Actions workflow: **Actions → Build Android APK → Run workflow**. Download the `rr-count-debug-apk` artifact from the completed run.

## Excel import template

First worksheet, first row headers (case-insensitive):

| name | price | stock | categories | active |
|---|---:|---:|---|---:|
| Example product | 12.50 | 8 | Category A, Category B | 1 |

`name` and `price` are required. Existing products are matched by name and updated; new names create products. `active` may be 1/0; omitted means active.

Exports:
- Products: name, price, current stock, categories, active.
- Receipts: one row per item, with receipt ID/date, item, quantity, unit price, line total, payment, comment, and receipt total.

All operational data is stored in the app's local SQLite database. No analytics or network calls are included.
