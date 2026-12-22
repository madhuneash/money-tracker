# Prints the text in the image named by $env:OCR_FILE, using the text reader built into Windows.
# Runs entirely on this machine.
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$null = [Windows.Storage.StorageFile, Windows.Storage, ContentType = WindowsRuntime]
$null = [Windows.Media.Ocr.OcrEngine, Windows.Foundation, ContentType = WindowsRuntime]
$null = [Windows.Graphics.Imaging.BitmapDecoder, Windows.Graphics, ContentType = WindowsRuntime]

$asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
} | Select-Object -First 1
function Wait-Result($operation, $type) {
    $task = $asTask.MakeGenericMethod($type).Invoke($null, @($operation))
    $task.Wait() | Out-Null
    $task.Result
}

$file = Wait-Result ([Windows.Storage.StorageFile]::GetFileFromPathAsync($env:OCR_FILE)) ([Windows.Storage.StorageFile])
$stream = Wait-Result ($file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
try {
    $decoder = Wait-Result ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
    $bitmap = Wait-Result ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
    $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages()
    $result = Wait-Result ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])
    $result.Lines | ForEach-Object {
        $words = @($_.Words | ForEach-Object { $_ })
        $at = $words[0].BoundingRect
        "{0}`t{1}`t{2}" -f [int]($at.Y + $at.Height / 2), [int]$at.X, $_.Text
        # Each word with its place, for pages laid out in columns.
        foreach ($w in $words) {
            $b = $w.BoundingRect
            "W`t{0}`t{1}`t{2}`t{3}`t{4}" -f [int]$b.X, [int]($b.X + $b.Width), [int]$b.Y, [int]($b.Y + $b.Height), $w.Text
        }
    }
} finally {
    $stream.Dispose()
}
