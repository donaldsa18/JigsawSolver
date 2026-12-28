@echo off
setlocal
pushd "%~dp0"
call mvn -DskipTests package
set "RESULT=%ERRORLEVEL%"
popd
exit /b %RESULT%
