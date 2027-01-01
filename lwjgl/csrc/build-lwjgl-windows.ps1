param(
  [Parameter(Mandatory)] [string] $Source,
  [Parameter(Mandatory)] [string] $Version
)

$ErrorActionPreference = 'Stop'
$vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
$vs = & $vswhere -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if (!$vs) { throw 'Visual Studio C++ x64 build tools are required.' }

$output = Join-Path $PSScriptRoot "..\build\windows-x64\$Version"
$modules = 'opengl', 'stb', 'tinyexr', 'lz4', 'meshoptimizer', 'xxhash'
Push-Location -LiteralPath $Source
try {
  # Ant command-line properties override the upstream defaults without editing the checkout.
  $bindings = [xml](Get-Content config/build-bindings.xml -Raw)
  $bindings.SelectNodes('/project/*/@name | /project/*/@property') | ForEach-Object {
    if ($_.Value -cmatch '^binding\.([a-z0-9]+)$') {
      $enabled = $Matches[1] -in $modules
      "$($_.Value)=$($enabled.ToString().ToLowerInvariant())"
    }
  } | Set-Content -Encoding ascii peroxicore.properties

  $env:LWJGL_BUILD_TYPE = "release/$Version"
  # The release tag includes the generated JNI sources.
  cmd.exe /d /c "call `"$vs\VC\Auxiliary\Build\vcvars64.bat`" && call ant -propertyfile peroxicore.properties compile-native-platform"
  if ($LASTEXITCODE) { throw "LWJGL native build failed ($LASTEXITCODE)" }

  foreach ($module in @('core') + $modules) {
    $path = if ($module -eq 'core') { 'org/lwjgl/lwjgl.dll' } else { "org/lwjgl/$module/lwjgl_$module.dll" }
    $file = Join-Path $output $path
    New-Item -ItemType Directory -Force -Path (Split-Path $file) | Out-Null
    Copy-Item -LiteralPath "bin/libs/native/windows/x64/$path" -Destination $file
    (Get-FileHash -LiteralPath $file -Algorithm SHA1).Hash | Set-Content -Encoding ascii "$file.sha1"
  }
} finally {
  Pop-Location
}
