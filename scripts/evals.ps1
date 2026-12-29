# Scores the bill reader, the assistant's tools and, if asked, a model. See docs/EVALS.md.
param([switch]$Model, [switch]$Cloud, [switch]$Save)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot)
$jdk = Get-ChildItem 'C:\Program Files\Microsoft\jdk-25*', 'C:\Program Files\Eclipse Adoptium\jdk-25*' -Directory -ErrorAction SilentlyContinue | Select-Object -Last 1
$bin = if ($jdk) { "$($jdk.FullName)\bin\" } else { '' }
$libs = 'lib\pdfbox-app-3.0.8.jar;lib\sqlite-jdbc-3.54.1.0.jar'
$work = Join-Path ([IO.Path]::GetTempPath()) "money-evals-$PID"
$results = 'data\evals\results'
New-Item -ItemType Directory -Force "$work\c", $results | Out-Null
try {
    $sources = @(Get-ChildItem src\spend, test\spend -Recurse -Filter *.java | ForEach-Object { $_.FullName })
    & "${bin}javac" --release 25 -encoding utf8 -cp $libs -d "$work\c" $sources
    if ($LASTEXITCODE) { throw 'It does not compile.' }
    Copy-Item -Recurse web "$work\c\web"
    $java = @('--enable-native-access=ALL-UNNAMED', '-cp', "$work\c;$libs")
    $photos = 'data\evals\sroie'
    if ($Cloud) {
        & "${bin}java" @java spend.ModelEval "$results\cloud.json" $photos --live
        if ($LASTEXITCODE) { throw 'The cloud model could not be scored.' }
        return
    }
    $files = @("$results\bills.json", "$results\tools.json")
    & "${bin}java" @java spend.BillEval $files[0] $photos
    if ($LASTEXITCODE) { throw 'The bill reader could not be scored.' }
    & python evals\agent_eval.py evals\cases.json $files[1] --part tools '--' "${bin}java" @java spend.EvalServer
    if ($Model) {
        # The same model and key as the app uses.
        $set = @{}
        if (Test-Path money-tracker.properties) { Get-Content money-tracker.properties | Where-Object { $_ -match '^\s*(llm\.\w+)\s*=\s*(.+)$' } | ForEach-Object { $set[$Matches[1]] = $Matches[2].Trim() } }
        if ($set['llm.url']) { $env:LLM_URL = $set['llm.url'] }
        if ($set['llm.model']) { $env:LLM_MODEL = $set['llm.model'] }
        $env:LLM_KEY_FILE = if ($set['llm.keyfile']) { $set['llm.keyfile'] } else { 'data\llm-key.txt' }
        $files += "$results\agent.json", "$results\model.json"
        & python evals\agent_eval.py evals\cases.json $files[2] --part agent --no-thinking '--' "${bin}java" @java spend.EvalServer
        & "${bin}java" @java spend.ModelEval $files[3] $photos --photos 40
        # The phone's own questions code with the same model, where Android's build tools are set up.
        if (Test-Path android\local.properties) {
            $env:MONEY_TRACKER_MODEL = if ($env:LLM_URL) { $env:LLM_URL.TrimEnd('/') -replace '/v1$', '' } else { 'http://127.0.0.1:8000' }
            $env:MONEY_TRACKER_MODEL_KEY = (Resolve-Path $env:LLM_KEY_FILE).Path
            $env:MONEY_TRACKER_MODEL_NAME = $env:LLM_MODEL
            if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }
            Push-Location android
            & .\gradlew.bat --offline testDebugUnitTest --tests '*AskTest.scoredWithTheLocalModel' --rerun -i | Select-String '^\s+(ok|WRONG|phone) '
            Pop-Location
        }
    }
    $keep = @(); if ($Save) { $keep = @('--save') }
    & python evals\compare.py evals\baseline.json @files @keep
    exit $LASTEXITCODE
} finally {
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
