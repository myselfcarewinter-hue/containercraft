@echo off
REM Phase 1 check: runs the tests and demos, writes everything to phase1-results.txt.
REM Double-click this file. When the window says DONE, tell Claude.
cd /d "%~dp0"
set OUT=phase1-results.txt
echo ===== Phase 1 run %DATE% %TIME% > %OUT%
echo ===== java -version >> %OUT%
java -version >> %OUT% 2>&1
echo ===== python --version >> %OUT%
python --version >> %OUT% 2>&1
echo Running tests (first run downloads Maven and JUnit, may take a few minutes)...
echo ===== mvn clean package (compiles + runs 31 tests) >> %OUT%
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0mvn-local.ps1" -B clean package >> %OUT% 2>&1
echo ===== maven exit code: %ERRORLEVEL% >> %OUT%
if exist target\containercraft-0.1.0-SNAPSHOT.jar (
  echo Running demos...
  echo ===== demo: python crash >> %OUT%
  java -jar target\containercraft-0.1.0-SNAPSHOT.jar run --name flaky-py -- python samples\flaky.py >> %OUT% 2>&1
  echo ===== demo: java hello >> %OUT%
  java -jar target\containercraft-0.1.0-SNAPSHOT.jar run --name hello-java -- java samples\Hello.java >> %OUT% 2>&1
  echo ===== demo: missing binary >> %OUT%
  java -jar target\containercraft-0.1.0-SNAPSHOT.jar run --name ghost -- nope-binary >> %OUT% 2>&1
)
echo ===== DONE >> %OUT%
echo.
echo DONE. Results saved to %CD%\%OUT%
pause
