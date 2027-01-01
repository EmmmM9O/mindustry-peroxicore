@echo off
setlocal
set "vswhere=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
set "vs="
for /f "usebackq tokens=*" %%i in (`"%vswhere%" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set "vs=%%i"
if not defined vs (
  echo Visual Studio C++ x64 build tools are required. 1>&2
  exit /b 1
)
call "%vs%\VC\Auxiliary\Build\vcvars64.bat" || exit /b 1

set "out=%~dp0..\build\windows-x64"
if /i "%~1"=="soloud" goto soloud

set "jni=%~dp0..\build\generated\c\core\peroxicore_lwjgl_JNI.c"
if not exist "%jni%" (
  echo Run gradlew.bat :lwjgl:compileWindowsX64 to generate the JNI bindings first. 1>&2
  exit /b 1
)
if not exist "%out%" mkdir "%out%"
pushd "%out%" || exit /b 1
cl /nologo /std:c11 /O2 /MT /c /DLWJGL_WINDOWS ^
  /I"%JAVA_HOME%\include" /I"%JAVA_HOME%\include\win32" /I"%~dp0core" ^
  "%jni%"
if errorlevel 1 (
  popd
  exit /b 1
)
cl /nologo /std:c++20 /EHsc /utf-8 /W4 /O2 /MT /LD ^
  /I"%JAVA_HOME%\include" /I"%JAVA_HOME%\include\win32" ^
  "%~dp0core\peroxicore.cpp" peroxicore_lwjgl_JNI.obj /link /OUT:peroxicore.dll
set "result=%errorlevel%"
popd
exit /b %result%

:soloud
set "build=%~dp0..\build\cmake-soloud"
cmake -S "%~dp0soloud" -B "%build%" -G "NMake Makefiles" -DCMAKE_BUILD_TYPE=Release ^
  "-DCMAKE_RUNTIME_OUTPUT_DIRECTORY=%out%\audio" || exit /b 1
cmake --build "%build%" --target soloud
exit /b %errorlevel%
