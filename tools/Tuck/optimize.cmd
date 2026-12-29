@echo off
setlocal
pushd "%~dp0.."
java -Xmx768m -jar "%~dp0tuck.jar" %*
set "RESULT=%ERRORLEVEL%"
popd
exit /b %RESULT%
