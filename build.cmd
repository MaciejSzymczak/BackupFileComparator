@echo off
rem Builds BackupFileComparator.jar from src (needs a JDK 11 or newer: javac and jar on the PATH, or JAVA_HOME).
rem EOLCleaner.jar must stay in the same folder as BackupFileComparator.jar.
setlocal
cd /d "%~dp0"
set "JAVAC=javac"
set "JAR=jar"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javac.exe" (
    set "JAVAC=%JAVA_HOME%\bin\javac.exe"
    set "JAR=%JAVA_HOME%\bin\jar.exe"
)
if exist build rmdir /s /q build
mkdir build\classes
"%JAVAC%" --release 11 -encoding UTF-8 -d build\classes src\*.java || goto :error
"%JAR%" --create --file BackupFileComparator.jar --main-class BackupFileComparator -C build\classes . || goto :error
rmdir /s /q build
echo Built BackupFileComparator.jar
exit /b 0
:error
echo BUILD FAILED
exit /b 1