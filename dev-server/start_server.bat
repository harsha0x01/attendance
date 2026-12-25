@echo off
rem Start the NRCM Attendance website server, then open http://localhost:8080
cd /d %~dp0
echo Starting NRCM Attendance website on http://localhost:8080 ...
echo (keep this window open while using the website)
python server.py
pause
