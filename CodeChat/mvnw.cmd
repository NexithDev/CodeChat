@ECHO OFF
SETLOCAL ENABLEDELAYEDEXPANSION
SET WRAPPER_JAR=.mvn\wrapper\maven-wrapper.jar
SET WRAPPER_PROPERTIES=.mvn\wrapper\maven-wrapper.properties

REM Determine project base dir
SET MAVEN_PROJECTBASEDIR=%CD%

IF NOT EXIST "%WRAPPER_JAR%" (
  IF NOT EXIST ".mvn\wrapper" mkdir ".mvn\wrapper"
  FOR /F "tokens=2 delims==" %%A IN ('findstr /R "^wrapperUrl=" "%WRAPPER_PROPERTIES%"') DO (
    SET WRAPPER_URL=%%A
  )
  IF NOT "%WRAPPER_URL%"=="" (
    powershell -NoProfile -Command "Invoke-WebRequest -UseBasicParsing '%WRAPPER_URL%' -OutFile '%WRAPPER_JAR%'" >NUL 2>&1
  )
)

SET JAVA_EXE=java
"%JAVA_EXE%" "-Dmaven.multiModuleProjectDirectory=%MAVEN_PROJECTBASEDIR%" -cp "%WRAPPER_JAR%" org.apache.maven.wrapper.MavenWrapperMain %*

