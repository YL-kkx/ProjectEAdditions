@rem
@rem Copyright 2015 the original author or authors.
@rem
@rem Licensed under the Apache License, Version 2.0 (the "License");
@rem you may not use this file except in compliance with the License.
@rem You may obtain a copy of the License at
@rem
@rem      https://www.apache.org/licenses/LICENSE-2.0
@rem
@rem Unless required by applicable law or agreed to in writing, software
@rem distributed under the License is distributed on an "AS IS" BASIS,
@rem WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
@rem See the License for the specific language governing permissions and
@rem limitations under the License.
@rem

@if "%DEBUG%"=="" @echo off
setlocal

set DIRNAME=%~dp0
if "%DIRNAME%"=="" set DIRNAME=.
@rem This is normally provided by the git repository, but we provide a fallback
set APP_BASE_NAME=gradlew
set APP_HOME=%DIRNAME%

@rem Resolve any symlinks in the path to this script
for %%i in ("%DIRNAME%") do set APP_HOME=%%~fi

@rem Set any special classloader option
set GRADLE_OPTS=%GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%"

@rem Determine the Java command to use to start the JVM
set JAVA_HOME=%JAVA_HOME%
if defined JAVA_HOME (
    if exist "%JAVA_HOME%\bin\java.exe" (
        set JAVACMD=%JAVA_HOME%\bin\java.exe
    ) else (
        echo.
        echo The JAVA_HOME environment variable is not defined correctly.
        echo.
        setlocal
        endlocal
        exit /b 1
    )
) else (
    set JAVACMD=java.exe
)

@rem Execute Gradle
"%JAVACMD%" %GRADLE_OPTS% -classpath "%APP_HOME%\gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain %*

@rem Set local scope errorlevel
endlocal & set ERRORLEVEL=%ERRORLEVEL%

if not "%GRADLE_EXIT_CONSOLE%"=="" exit %ERRORLEVEL%
exit /b %ERRORLEVEL%
