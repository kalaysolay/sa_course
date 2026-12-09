@echo off
cd /d "%~dp0tools\course-demo"
node demo.mjs attach
if errorlevel 1 (
  pause
  exit /b 1
)
start "" "http://localhost:8080/course.html?id=system-analysis-local-demo"
