"""NRCM portal client + attendance parser.

All URLs, form fields, and DOM selectors were verified against the live site on
2026-12-22 (see EXTRACTION_SPEC.md). Python standard library only.

The browser cannot call the portal directly (CORS), so this module performs the
login and extraction server-side, exactly like the Android WebView would.
"""

import http.cookiejar
import math
import re
import urllib.error
import urllib.parse
import urllib.request

BASE_URL = "https://www.nrcmec.org/Student/"
LOGIN_URL = BASE_URL + "login.php"
ATTENDANCE_URL = BASE_URL + "Date_wise_attendance"
LOGOUT_URL = BASE_URL + "logout"

UA = ("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")


class PortalError(Exception):
    """Typed portal error: kind is one of
    invalid_credentials | session_expired | site_unavailable | parse_error."""

    def __init__(self, kind: str, message: str):
        super().__init__(message)
        self.kind = kind
        self.message = message


# --------------------------------------------------------------------- parsing

def _stat_block(attended: int, conducted: int) -> dict:
    pct = (attended * 100.0 / conducted) if conducted else 0.0
    safe = conducted > 0 and pct >= 75.0
    additional = 0 if safe else max(
        0, math.ceil((0.75 * conducted - attended) / 0.25)) if conducted else 0
    max_missable = max(0, math.floor(attended / 0.75 - conducted)) if conducted else 0
    return {
        "present": attended,
        "total": conducted,
        "missed": max(0, conducted - attended),
        "percentage": round(pct, 2),
        "safe": safe,
        "additionalToReach75": additional,
        "maxMissable": max_missable,
    }


def parse_attendance(html: str) -> dict:
    """Parse the verified DOM of Date_wise_attendance into a data dict.

    Structure (verified):
      ul#monthTabsContent > div.tab-pane#July-2026
        div.stat-card > h6 'Present'|'Total Classes'|'Percentage' + div.stat-value
        table.attendance-table > tbody > tr
            td > strong '16-07-2026' + small 'Thu'
            td.Present → P | td.absent → A
    """
    title = re.search(r"Semester Attendance[^<]*?from\s+([^<]+?)\s*</h4>", html, re.S)
    semester_start = title.group(1).strip() if title else ""

    months, days = [], []
    for chunk in re.split(r'<div class="tab-pane', html)[1:]:
        idm = re.search(r'id="([A-Za-z]+-\d{4})"', chunk)
        if not idm:
            continue

        def stat(label: str) -> str:
            m = re.search(
                r"<h6>\s*" + label + r"\s*</h6>\s*"
                r'<div class="stat-value[^"]*"[^>]*>\s*([\d.,]+)\s*%?\s*</div>',
                chunk, re.S)
            return (m.group(1).replace(",", "") if m else "0").strip() or "0"

        months.append({
            "id": idm.group(1),
            "present": int(stat("Present")),
            "total": int(stat("Total Classes")),
            "percentage": float(stat("Percentage")),
        })

        for row in re.findall(r"<tr>(.*?)</tr>", chunk, re.S):
            dm = re.search(r"<strong>\s*([^<]+?)\s*</strong>", row)
            if not dm:
                continue
            wm = re.search(r"<small[^>]*>\s*([A-Za-z]+)\s*</small>", row)
            periods = []
            for cls in re.findall(r'<td[^>]*class="([^"]*)"[^>]*>', row):
                c = " " + cls + " "
                if " Present " in c:
                    periods.append("P")
                elif " absent " in c:
                    periods.append("A")
                else:
                    periods.append("-")
            days.append({
                "date": dm.group(1).strip(),
                "weekday": wm.group(1).strip() if wm else "",
                "monthId": idm.group(1),
                "periods": periods,
            })

    if not months:
        raise PortalError("parse_error", "No attendance data found on the page.")
    if all(m["total"] == 0 for m in months) and not days:
        raise PortalError("parse_error", "The attendance page contains no class records.")

    overall_present = sum(m["present"] for m in months)
    overall_total = sum(m["total"] for m in months)

    # cross-check stat cards against the individual P/A cells
    cell_present = cell_total = 0
    for d in days:
        for p in d["periods"]:
            if p == "P":
                cell_present += 1
                cell_total += 1
            elif p == "A":
                cell_total += 1

    period_count = max((len(d["periods"]) for d in days), default=0)
    periods = []
    for i in range(period_count):
        p = t = 0
        for d in days:
            if i < len(d["periods"]):
                if d["periods"][i] == "P":
                    p += 1
                    t += 1
                elif d["periods"][i] == "A":
                    t += 1
        block = _stat_block(p, t)
        block["name"] = f"P{i + 1}"
        periods.append(block)

    return {
        "semesterStart": semester_start,
        "overall": _stat_block(overall_present, overall_total),
        "months": [
            {**_stat_block(m["present"], m["total"]),
             "label": m["id"].replace("-", " "),
             "id": m["id"],
             "portalPercentage": m["percentage"]}
            for m in months
        ],
        "days": days,
        "periods": periods,
        "crossCheck": {
            "statCards": [overall_present, overall_total],
            "tableCells": [cell_present, cell_total],
            "ok": (overall_present == cell_present and overall_total == cell_total),
        },
    }


# --------------------------------------------------------------------- session

class PortalSession:
    """One client's authenticated portal session (holds the PHPSESSID cookie)."""

    def __init__(self):
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(
            urllib.request.HTTPCookieProcessor(self.jar))
        self.roll_no = ""

    def _open(self, req: urllib.request.Request):
        try:
            return self.opener.open(req, timeout=30)
        except urllib.error.HTTPError as e:
            raise PortalError("site_unavailable", f"The portal returned HTTP {e.code}.")
        except (urllib.error.URLError, TimeoutError, OSError):
            raise PortalError("site_unavailable",
                              "The college portal is not reachable right now.")

    def login(self, roll_no: str, password: str) -> None:
        body = urllib.parse.urlencode(
            {"roll_no": roll_no, "password": password}).encode()
        req = urllib.request.Request(LOGIN_URL, data=body, headers={
            "User-Agent": UA,
            "Content-Type": "application/x-www-form-urlencoded",
        })
        resp = self._open(req)
        final_url = resp.geturl()
        page = resp.read().decode("utf-8", "replace")
        # Verified behaviour: success = 302 to /Student/index; failure = the
        # login page with 'Invalid Roll Number or Password' (SweetAlert).
        if "/Student/login" in final_url or "Invalid Roll Number or Password" in page:
            raise PortalError("invalid_credentials",
                              "Invalid roll number or password.")
        self.roll_no = roll_no

    def fetch_attendance(self) -> dict:
        req = urllib.request.Request(ATTENDANCE_URL, headers={"User-Agent": UA})
        resp = self._open(req)
        final_url = resp.geturl()
        if "/Student/login" in final_url:
            raise PortalError("session_expired",
                              "Your session has expired. Please log in again.")
        html = resp.read().decode("utf-8", "replace")
        return parse_attendance(html)

    def logout(self) -> None:
        try:
            req = urllib.request.Request(LOGOUT_URL, headers={"User-Agent": UA})
            self._open(req)
        except PortalError:
            pass
        self.jar.clear()
