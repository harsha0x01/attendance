# NRCM Attendance — Website

A website that logs in to the NRCM student portal and shows your attendance
(overall, month-wise, period-wise) with a 75% calculator and a refresh button.

## How to run it (on your own computer)

1. Make sure **Python 3** is installed (`python3 --version` — any Python 3.8+ works).
2. Double-click **`start_server.bat`** (Windows) or run **`start_server.sh`** (Linux/Mac):
   ```
   sh start_server.sh
   ```
3. Open **http://localhost:8080** in your browser.
4. Sign in with your **college portal roll number and password**.

That's it — no installs, no database, no cloud. The server talks directly to
`www.nrcmec.org` and the page shows your real attendance.

## Files

| File | Purpose |
|---|---|
| `start_server.sh` / `start_server.bat` | one-click start |
| `server.py` | web server + login/attendance API |
| `portal.py` | college portal client + attendance parser |
| `public/index.html` | the website UI |

## Notes

- Your password is used only to sign in to the college portal and is never stored.
- "Refresh Attendance" re-reads the portal on demand — there is no background syncing.
- Attendance is period-wise (P1–P6) because the college portal does not publish
  subject names together with attendance.
