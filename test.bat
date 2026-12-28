@echo off
setlocal
pushd "%~dp0"
call mvn clean verify
set "RESULT=%ERRORLEVEL%"
popd
exit /b %RESULT%
