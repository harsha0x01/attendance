# Verified Extraction Spec — NRCM Student Portal
### PHASE 1 COMPLETE — every fact below was verified against the live site on 2026-12-22 (account data fetched with user-provided credentials, session destroyed afterwards)

## 1. Authentication

| Aspect | Verified behaviour |
|---|---|
| Login endpoint | `POST https://www.nrcmec.org/Student/login.php` (`Content-Type: application/x-www-form-urlencoded`) |
| Fields | `roll_no`, `password` (classic form post — no CAPTCHA, no OTP, no CSRF token) |
| **Success** | **HTTP `302`, `Location: index`** + `PHPSESSID` cookie (`secure`, `path=/`) |
| Failure | HTTP `200`, body contains SweetAlert2 script with text `"Invalid Roll Number or Password. Contact Website Admin"`, then JS redirect to `login.php` |
| Protected page without session | HTTP `302` → `login.php` |
| Logout | `GET /Student/logout` → `302` → `login.php` (verified: session dies immediately) |
| Post-login landing page | `/Student/index` (dashboard; contains "Welcome, {roll_no}") |

**App integration:** WebView + `CookieManager` (accept cookies, `flush()`). Auto-fill `#roll_no`/`#password` DOM fields and click `button[type=submit]`, or let the user type. Login success detector: navigation to any `/Student/…` URL **other than** `login.php`. Failure detector: URL remains `login.php` + error text present.

## 2. Attendance page — `GET /Student/Date_wise_attendance`

- **~412 KB, fully server-rendered. NO AJAX / fetch / XHR anywhere.** All months arrive in one response.
- Title/H4: `"Semester Attendance (Month-wise) from {start date}"` (semester start date extractable from this text).

### Verified DOM

```
ul#monthTabs > li > button.nav-link
    id="July-2026-tab"  data-bs-target="#July-2026"  (Bootstrap tabs)
    text "Jul 2026" + <span class="badge …">69%</span>     ← rounded month %

div#monthTabsContent > div.tab-pane#July-2026  (one per month, all pre-rendered)
    div.stat-card > h6 "Present"        + div.stat-value.text-success   = 54
    div.stat-card > h6 "Total Classes"  + div.stat-value.text-primary   = 78
    div.stat-card > h6 "Percentage"     + div.stat-value (inline color) = 69.23%
    div.table-responsive > table.attendance-table
        thead th: Date | P1 | P2 | P3 | P4 | P5 | P6
        tbody tr:
            td: <strong>16-07-2026</strong><br><small class="text-muted">Thu</small>
            td.Present → "P"      td.absent → "A"      ← NOTE THE CASE: .Present / .absent
```

- Pane IDs use the **full English month name**: `July-2026`, `August-2026`, … `December-2026`.
- **No subject information anywhere** — no `title`, no tooltip `data-*`, no subject column (verified by exhaustive attribute scan).
- Month-switching is pure client-side Bootstrap tab JS (script list contains no network calls).

### Verified sample data (cross-checked: stat cards == cell counts)

| Month pane | Present | Total | % | Tab badge |
|---|---|---|---|---|
| July-2026 | 54 | 78 | 69.23% | 69% |
| August-2026 | 78 | 132 | 59.09% | 59% |
| September-2026 | 99 | 132 | 75.00% | 75% |
| October-2026 | 59 | 96 | 61.46% | 61% |
| November-2026 | 111 | 144 | 77.08% | 77% |
| December-2026 | 8 | 10 | 80.00% | 80% |
| **Overall (cells)** | **409** | **592** | **69.09%** | — |

## 3. Time Table — `GET /Student/time-table`

- NOT a period grid: a list of `.timetable-card[data-branch][data-year][data-sem][data-section]`, each containing a **PDF link** (`https://nrcmec.org/images/Timetables/{year}/{branch}/{hash}.pdf`).
- **Subjects exist only inside those PDFs.** → true subject-wise attendance cannot be scraped from HTML.

## 4. Dashboard — `GET /Student/index`

- No attendance/subject data. Used only as post-login landing page (login-success detection).

## 5. App data model (derived)

```kotlin
data class MonthStat(monthId: String, label: String, present: Int, total: Int, percentage: Double)
data class DayRow(date: String, weekday: String, periods: List<Char>) // 'P' | 'A'
data class AttendanceData(
    semesterStart: String,
    months: List<MonthStat>,
    days: List<DayRow>,
    overallPresent: Int, overallTotal: Int
)
```

Derived: period-wise aggregates (per Pn: attended/conducted), month-wise, overall.

**75% calculator (exact):**
- Additional classes needed: `x = max(0, ceil((0.75·C − A) / 0.25))` where A = attended, C = conducted.
- Max classes missable while staying ≥ 75%: `m = floor(A / 0.75 − C)` (clamped ≥ 0).

## 6. `evaluateJavascript()` extraction selectors (all verified)

```js
// month panes:      document.querySelectorAll('#monthTabsContent .tab-pane')
// month label:      pane.id  → "July-2026"
// stats:            pane.querySelectorAll('.stat-card') → h6 label + .stat-value text
// rows:             pane.querySelectorAll('table.attendance-table tbody tr')
// date cell:        row.cells[0].querySelector('strong').textContent  (+ small → weekday)
// period cells:     Array.from(row.cells).slice(1) → classList.contains('Present') ? 'P'
//                    : classList.contains('absent') ? 'A' : '-'
```

## 7. Error / edge handling for the app

- Session expiry → WebView hits `302 → login.php` → detect URL, show "Session expired, please log in again".
- Failure text detector: body contains `"Invalid Roll Number or Password"`.
- Trust `stat-card` values over tab badges (badges are rounded).
- July starts mid-month ("from July 16, 2026") — days list is per-semester, not per-calendar-month.
- Unexpected DOM (0 panes / 0 rows) → show "Unexpected page structure" error, never fake data.

## 8. Security notes

- Restrict WebView navigation to `*.nrcmec.org` (menu contains external links: WhatsApp, Facebook, exams.nrcmec.org, library.nrcmec.org).
- No JS bridge for credentials; cookies handled only by `CookieManager`.
- `PHPSESSID` observed without `HttpOnly` — keep app-side handling minimal, never inject cookies into external pages.
