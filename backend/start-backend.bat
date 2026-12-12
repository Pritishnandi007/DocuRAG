@echo off
REM 1. Ensure working directory is always the backend folder
cd /d "%~dp0"

REM 2. Set Java and Maven environment
set "JAVA_HOME=C:\Program Files\Java\jdk-21"
set "PATH=%PATH%;%USERPROFILE%\tools\maven\bin"

REM 3. Locate root .env file relative to this batch script
set "ENV_FILE=%~dp0..\.env"

if not exist "%ENV_FILE%" (
    echo [ERROR] .env file not found at: "%ENV_FILE%"
    exit /b 1
)

REM 4. Load environment variables from .env
REM - usebackq: handles quotes and paths with spaces
REM - eol=#: skips comment lines starting with #
REM - tokens=1,* delims==: splits on first '=', preserving '=' in values (Base64 secrets, DB URLs)
for /f "usebackq eol=# tokens=1,* delims==" %%a in ("%ENV_FILE%") do (
    if not "%%a"=="" (
        set "%%a=%%b"
    )
)

REM 5. Verify that JWT_SECRET is loaded before starting Spring Boot
if not defined JWT_SECRET (
    echo [ERROR] JWT_SECRET was not found or could not be loaded from: "%ENV_FILE%"
    exit /b 1
)

if not defined SPRING_PROFILES_ACTIVE (
    set "SPRING_PROFILES_ACTIVE=local"
)

echo [*] Loaded environment configuration from root .env
echo [*] Active Spring profile: %SPRING_PROFILES_ACTIVE%
echo [*] Starting Spring Boot backend on http://localhost:8080 ...
mvn spring-boot:run
