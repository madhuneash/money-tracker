# Checks every file that git would publish for personal or private data, before you push.
#   powershell -ExecutionPolicy Bypass -File .\scripts\check-private-data.ps1
# It looks at exactly the files git would include (the same .gitignore rules), even before `git init`.
# Exit code 0 means nothing was found; 1 means something needs a look (each finding is listed).
#
# Your own words to look for (your name, address, employer, account nicknames, family names...) go
# in data\private-words.txt, one per line. That file is ignored by git and is never printed: a match
# is reported by its line number in that file, not by the word.
#
# A line that is fine but trips a check (a made-up test value, say) can carry the marker
# "private-check: ok" in a comment. Use it sparingly; anyone reading the code will see it.
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)

# ---- the files git would publish
if (Test-Path .git) {
    $files = git ls-files --cached --others --exclude-standard
} else {
    $tmp = Join-Path ([IO.Path]::GetTempPath()) ("mt-check-" + [guid]::NewGuid())
    git init -q $tmp | Out-Null
    try { $files = git --git-dir="$tmp\.git" --work-tree=. ls-files --others --exclude-standard }
    finally { Remove-Item $tmp -Recurse -Force }
}
if ($LASTEXITCODE) { throw 'git could not list the files. Is git installed?' }
$files = @($files | Where-Object { $_ })
$findings = New-Object System.Collections.Generic.List[string]
function Found($file, $line, $what) { $findings.Add(("{0}:{1}  {2}" -f $file, $line, $what)) }

# ---- files that should never be published at all
$neverFiles = '\.(db|sqlite|bak|pdf|p12|pfx|pem|key|jks|keystore|apk|aab|heic)$|(^|/)(local\.properties|money-tracker\.properties|private-words\.txt)$|token|-key\.txt$'
$imageOk    = '^android/app/src/main/res/|^android/icon/|^docs/images/' # docs/images: made by scripts\screenshots.ps1 from invented data
foreach ($f in $files) {
    if ($f -match $neverFiles) { Found $f 0 'file type that holds private data or keys' }
    if ($f -match '\.csv$' -and $f -notmatch '^test/fixtures/') { Found $f 0 'CSV outside test/fixtures (bank exports are CSV)' }
    if ($f -match '\.(png|jpe?g|gif|webp|bmp)$' -and $f -notmatch $imageOk) { Found $f 0 'image outside the app icon folders (a bill or screenshot?)' }
    if ($f -match '^data/') { Found $f 0 'inside data/, where your own data lives' }
}

# ---- words that identify you
$private = @()
if (Test-Path data\private-words.txt) {
    $n = 0
    foreach ($w in [IO.File]::ReadAllLines((Resolve-Path data\private-words.txt))) {
        $n++
        $w = $w.Trim()
        if ($w.Length -ge 3 -and -not $w.StartsWith('#')) { $private += [pscustomobject]@{ N = "private-words.txt line $n"; Rx = [regex]::Escape($w) } }
    }
} else {
    Write-Host 'Tip: list your name, address and other personal words in data\private-words.txt for a closer check.' -ForegroundColor Yellow
}
# Your Windows sign-in name and git identity are checked too, as they often end up in paths and files.
if ($env:USERNAME.Length -ge 3) { $private += [pscustomobject]@{ N = 'your Windows user name'; Rx = '\b' + [regex]::Escape($env:USERNAME) + '\b' } }
foreach ($key in 'user.name', 'user.email') {
    $v = git config --global $key 2>$null
    if ($v -and $v.Length -ge 3) { $private += [pscustomobject]@{ N = "your git $key"; Rx = [regex]::Escape($v) } }
}

# ---- patterns of private data
$checks = [ordered]@{
    'email address'            = '[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}'
    'UK phone number'          = '(\+44\s?7\d{3}|\b07\d{3})\s?\d{3}\s?\d{3}\b'
    'UK sort code'             = '\b\d{2}-\d{2}-\d{2}\b'
    'IBAN'                     = '\b[A-Z]{2}\d{2}[A-Z]{4}\d{14}\b'
    'National Insurance number'= '\b[A-CEGHJ-PR-TW-Z]{2}\s?\d{2}\s?\d{2}\s?\d{2}\s?[A-D]\b'
    'UK postcode'              = '\b[A-Z]{1,2}\d[A-Z\d]? \d[ABD-HJLNP-UW-Z]{2}\b'
    'personal folder path'     = '[A-Za-z]:[\\/]+Users[\\/]+(?!(Public|yourname|you)\b)[^\\/\s"''%$<>]+'
    'secret key or token'      = '^\s*-----BEGIN [A-Z ]*PRIVATE KEY-----|\b(sk-[A-Za-z0-9]{20,}|ghp_[A-Za-z0-9]{30,}|AKIA[A-Z0-9]{16}|xox[bp]-[A-Za-z0-9-]{10,})'
    # Not a version number such as lib-3.54.1.0 or :2.0.27.0
    'IP address'               = '(?<![-:@v\w.])(?:\d{1,3}\.){3}\d{1,3}(?![.\w-])'
}
# Made-up or standard values used in the code and tests.
$okEmail = '@(example\.(com|org|net)|anthropic\.com)$'
$okIp    = '^(127\.0\.0\.1|0\.0\.0\.0|255\.255\.255\.\d+|192\.168\.1\.(1|20|22|100|254)|10\.0\.5\.9|100\.101\.102\.103|8\.8\.8\.8|1\.2\.3\.4|\d+\.\d+\.\d+)$'
$card    = '\b(?:\d[ -]?){13,19}\b'
$okCards = '^(4111111111111111|4242424242424242|4929123456789012|[12]+)$'
function Luhn([string]$digits) {
    $sum = 0; $alt = $false
    for ($i = $digits.Length - 1; $i -ge 0; $i--) {
        $d = [int]::Parse($digits[$i]); if ($alt) { $d *= 2; if ($d -gt 9) { $d -= 9 } }
        $sum += $d; $alt = -not $alt
    }
    return ($sum % 10) -eq 0
}

$binary = '\.(png|jpe?g|gif|webp|ico|jar|class|so|dll|exe|zip|ttf|otf|woff2?)$'
foreach ($f in $files) {
    if ($f -match $binary -or -not (Test-Path -LiteralPath $f -PathType Leaf)) { continue }
    $lines = [IO.File]::ReadAllLines((Resolve-Path -LiteralPath $f))
    for ($i = 0; $i -lt $lines.Length; $i++) {
        $line = $lines[$i]
        if ($line -match 'private-check: ok') { continue }
        $line = $line -replace 'data:[a-z]+/[a-z+.-]+;base64,[A-Za-z0-9+/=]+', '' # embedded pictures
        foreach ($p in $private) { if ($line -match $p.Rx) { Found $f ($i + 1) ("matches " + $p.N) } }
        foreach ($name in $checks.Keys) {
            foreach ($m in [regex]::Matches($line, $checks[$name])) {
                $v = $m.Value
                if ($name -eq 'email address' -and $v -match $okEmail) { continue }
                if ($name -eq 'IP address' -and ($v -match $okIp -or $line -match ("version|-" + [regex]::Escape($v)))) { continue }
                if ($name -eq 'UK sort code' -and $line -match '\d{4}-\d{2}-\d{2}') { continue } # an ISO date, not a sort code
                Found $f ($i + 1) "$name ($v)"
            }
        }
        foreach ($m in [regex]::Matches($line, $card)) {
            $digits = $m.Value -replace '[ -]', ''
            if ($digits.Length -ge 13 -and (Luhn $digits) -and $digits -notmatch $okCards -and $digits -notmatch '^(\d)\1+$') {
                Found $f ($i + 1) 'possible card number'
            }
        }
    }
}

Write-Host ("Checked {0} files that git would publish." -f $files.Count)
if ($findings.Count) {
    Write-Host ("{0} thing(s) to look at:" -f $findings.Count) -ForegroundColor Red
    $findings | ForEach-Object { Write-Host "  $_" }
    exit 1
}
Write-Host 'No personal or private data found.' -ForegroundColor Green
exit 0
