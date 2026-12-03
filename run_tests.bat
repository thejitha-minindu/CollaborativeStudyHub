@echo off
setlocal
cd /d "%~dp0"

rem Runs the server-hosting test suites inside a throwaway workspace (build\test-workspace)
rem so they never add test rooms, messages or uploads to your real data\ and shared_storage\.
rem Close any running StudyHub host first: the tests need ports 9000, 9005, 9443, 9876, 9877.

set JAVA_CMD=java
if exist "%JAVA_HOME%\bin\java.exe" (
    set "JAVA_CMD=%JAVA_HOME%\bin\java.exe"
) else (
    for /d %%i in ("%ProgramFiles%\Java\jdk-*") do (
        if exist "%%i\bin\java.exe" set "JAVA_CMD=%%i\bin\java.exe"
    )
)

call "%~dp0build.bat"
if errorlevel 1 exit /b 1

set "CLASSES=%~dp0out"
set "WORKSPACE=%~dp0build\test-workspace"
if exist "%WORKSPACE%" rmdir /s /q "%WORKSPACE%"
mkdir "%WORKSPACE%\build"

pushd "%WORKSPACE%"
echo.
echo === Discovery grouping tests (offline) ===
"%JAVA_CMD%" -cp "%CLASSES%" com.studyhub.test.DiscoveryGroupingTest
if errorlevel 1 goto failed
echo.
echo === Integration tests (workspace: build\test-workspace) ===
"%JAVA_CMD%" -cp "%CLASSES%" com.studyhub.test.VerifyIntegrationTest
if errorlevel 1 goto failed
echo.
echo === Host lifecycle tests ===
"%JAVA_CMD%" -cp "%CLASSES%" com.studyhub.test.ServerLifecycleTest
if errorlevel 1 goto failed
popd

echo.
echo [TESTS PASSED] Your real data\ and shared_storage\ were not touched.
exit /b 0

:failed
set "STATUS=%ERRORLEVEL%"
popd
echo.
echo [TESTS FAILED] See the output above. Test files are in build\test-workspace.
exit /b %STATUS%
