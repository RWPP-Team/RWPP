param(
    [string]$JdkHome = $(if($env:JAVA_HOME){$env:JAVA_HOME}else{'D:/jdk-jbr-25'}),
    [string]$Configuration = 'Release'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$build = Join-Path $root 'build/rwpp-native-msvc'
$jdk = (Resolve-Path $JdkHome).Path
& cmake -S $PSScriptRoot -B $build -G 'Visual Studio 17 2022' -A x64 "-DRW_JAVA_HOME=$jdk"
if ($LASTEXITCODE -ne 0) { throw "RWPP JNI CMake configuration failed ($LASTEXITCODE)" }
cmake --build $build --config $Configuration --parallel 4
if ($LASTEXITCODE -ne 0) { throw "RWPP JNI build failed ($LASTEXITCODE)" }
$built = Join-Path $build "$Configuration/rwpp-base-engine.dll"
if(-not (Test-Path $built)){ throw "Native RWPP JNI DLL was not produced: $built" }
$destination = Join-Path $root 'build/rwpp-base-engine.dll'
Copy-Item -LiteralPath $built -Destination $destination -Force
Get-FileHash -LiteralPath $destination -Algorithm SHA256
