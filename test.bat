@echo off
setlocal
pushd "%~dp0"
call mvn clean verify "-Djava.awt.headless=true"
set "RESULT=%ERRORLEVEL%"
popd
exit /b %RESULT%
