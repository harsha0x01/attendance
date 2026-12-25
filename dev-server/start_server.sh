#!/bin/sh
# Start the NRCM Attendance website server, then open http://localhost:8080
cd "$(dirname "$0")"
echo "Starting NRCM Attendance website on http://localhost:8080 ..."
echo "(keep this window open while using the website)"
python3 server.py
