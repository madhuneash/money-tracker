# Downloads the two libraries the laptop app needs into lib\, from Maven Central, and checks each
# against its known SHA-1 so a changed or damaged file is refused. Run once after cloning:
#   powershell -ExecutionPolicy Bypass -File .\scripts\get-libs.ps1
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
New-Item -ItemType Directory -Force lib | Out-Null

$libs = @(
    @{ File = 'pdfbox-app-3.0.8.jar';     Sha1 = 'ecb914afafb42737b0a49a63f250fab976c3a97b'
       Url  = 'https://repo1.maven.org/maven2/org/apache/pdfbox/pdfbox-app/3.0.8/pdfbox-app-3.0.8.jar' },
    @{ File = 'sqlite-jdbc-3.54.1.0.jar'; Sha1 = 'b74a59de3ae1dbab7c550fe7c46099980261a676'
       Url  = 'https://repo1.maven.org/maven2/org/xerial/sqlite-jdbc/3.54.1.0/sqlite-jdbc-3.54.1.0.jar' }
)

foreach ($lib in $libs) {
    $path = Join-Path 'lib' $lib.File
    if ((Test-Path $path) -and (Get-FileHash $path -Algorithm SHA1).Hash -eq $lib.Sha1) {
        Write-Host "$($lib.File): already here"
        continue
    }
    Write-Host "$($lib.File): downloading"
    Invoke-WebRequest $lib.Url -OutFile "$path.part" -UseBasicParsing
    if ((Get-FileHash "$path.part" -Algorithm SHA1).Hash -ne $lib.Sha1) {
        Remove-Item "$path.part"
        throw "$($lib.File) did not match its expected SHA-1, so it was deleted. Try again later."
    }
    Move-Item "$path.part" $path -Force
}
Write-Host 'Libraries ready. Next: .\build.ps1'
