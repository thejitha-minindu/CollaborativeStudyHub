@echo off
setlocal
cd /d "%~dp0"

rem Resets this computer's StudyHub workspace data. Never touches certs\ (server identity
rem and message key), so clients keep trusting this host. Keeps the .gitkeep placeholders.

echo ===================================================
echo   StudyHub - Reset workspace data
echo ===================================================
echo.

rem A running host would write its in-memory state back after we delete it.
powershell -NoProfile -Command "if (Get-NetTCPConnection -State Listen -LocalPort 9000,9005,9443 -ErrorAction SilentlyContinue) { exit 1 }"
if errorlevel 1 (
    echo A StudyHub server is still running on this computer.
    echo Stop it first: press Ctrl+C in the server window and close all StudyHub windows.
    echo Then run reset_workspace.bat again.
    echo.
    pause
    exit /b 1
)

echo What do you want to delete?
echo.
echo   1  Chat messages only          (accounts, rooms and shared files are kept)
echo   2  Chat messages + shared files (accounts and rooms are kept)
echo   3  Everything                  (messages, files, rooms, pins and accounts;
echo                                   default rooms and built-in accounts come back)
echo   4  My downloaded copies only   (the downloads\ folder on this computer)
echo   Q  Quit without deleting anything
echo.
set "CHOICE="
set /p "CHOICE=Choose 1, 2, 3, 4 or Q: "

if /i "%CHOICE%"=="1" (
    set "WHAT=all chat messages"
    goto confirm
)
if /i "%CHOICE%"=="2" (
    set "WHAT=all chat messages and shared files"
    goto confirm
)
if /i "%CHOICE%"=="3" (
    set "WHAT=EVERYTHING (messages, files, rooms, pins and accounts)"
    goto confirm
)
if /i "%CHOICE%"=="4" (
    set "WHAT=your downloaded copies in downloads\"
    goto confirm
)
echo Nothing was deleted.
goto done

:confirm
echo.
echo This permanently deletes %WHAT%.
set "SURE="
set /p "SURE=Type YES to continue: "
if not "%SURE%"=="YES" (
    echo Cancelled. Nothing was deleted.
    goto done
)
echo.

if "%CHOICE%"=="1" goto messages
if "%CHOICE%"=="2" goto messages_and_files
if "%CHOICE%"=="3" goto everything
if "%CHOICE%"=="4" goto downloads

:messages
if exist "data\history_*.log" del /q "data\history_*.log"
echo Deleted chat messages.
goto finished

:messages_and_files
if exist "data\history_*.log" del /q "data\history_*.log"
if exist "data\vault_index.db" del /q "data\vault_index.db"
call :clear_shared_storage
echo Deleted chat messages and shared files.
goto finished

:everything
if exist "data" rmdir /s /q "data"
call :clear_shared_storage
echo Deleted all workspace data. certs\ was kept.
goto finished

:downloads
if exist "downloads" rmdir /s /q "downloads"
echo Deleted your downloaded copies.
goto finished

:clear_shared_storage
rem Remove every room folder and file in shared_storage\ except the .gitkeep placeholder.
if not exist "shared_storage" exit /b 0
for /d %%D in ("shared_storage\*") do rmdir /s /q "%%D"
for %%F in ("shared_storage\*") do if /i not "%%~nxF"==".gitkeep" del /q "%%F"
exit /b 0

:finished
echo.
echo Done. Start the server again with run_server.bat (or Host from the app).

:done
echo.
pause
exit /b 0
