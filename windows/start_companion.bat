@echo off
cd /d "%~dp0"
echo Starting Nexus Windows 11 Companion (User-Space, Local LAN Only)...
echo Close the Nexus window at any time to stop the server completely.
if exist ".venv\Scripts\python.exe" (
  ".venv\Scripts\python.exe" -m src.main
) else (
  python -m src.main
)
