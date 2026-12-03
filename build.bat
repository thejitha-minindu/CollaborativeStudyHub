@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"

echo ===================================================
echo   Compiling Collaborative Study Hub (Java SE 17+)   
echo ===================================================

set JAVAC_CMD=javac
if exist "%JAVA_HOME%\bin\javac.exe" (
    set "JAVAC_CMD=%JAVA_HOME%\bin\javac.exe"
) else (
    for /d %%i in ("%ProgramFiles%\Java\jdk-*") do (
        if exist "%%i\bin\javac.exe" set "JAVAC_CMD=%%i\bin\javac.exe"
    )
)

if not exist out mkdir out
rem Quote each path (and use forward slashes) so folders containing spaces,
rem such as C:\Users\First Last\..., are passed to javac as single arguments.
(for /r src %%f in (*.java) do (
    set "SRC=%%f"
    echo "!SRC:\=/!"
)) > sources.txt
"%JAVAC_CMD%" --release 17 -encoding UTF-8 -d out @sources.txt
set COMPILE_STATUS=%ERRORLEVEL%
del sources.txt

if %COMPILE_STATUS% EQU 0 (
    echo [BUILD SUCCESS] All classes compiled cleanly to out\
) else (
    echo [BUILD FAILED] Compilation errors occurred.
)
exit /b %COMPILE_STATUS%
