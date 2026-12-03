# Ensure all .ps1 files under the project root are UTF-8 WITH BOM.
# PowerShell 5.1 decodes BOM-less files as ANSI and mangles Chinese comments,
# which breaks parsing. This script is ASCII-only on purpose.
$root = Split-Path $PSScriptRoot -Parent
$encOut = New-Object System.Text.UTF8Encoding($true)
$encIn = New-Object System.Text.UTF8Encoding($false)
$count = 0
Get-ChildItem $root -Recurse -Filter *.ps1 |
    Where-Object { $_.FullName -notlike '*\pc\bin\*' -and $_.FullName -notlike '*\pc\obj\*' } |
    ForEach-Object {
        $bytes = [System.IO.File]::ReadAllBytes($_.FullName)
        $hasBom = ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF)
        if (-not $hasBom) {
            $text = $encIn.GetString($bytes)
            [System.IO.File]::WriteAllText($_.FullName, $text, $encOut)
            Write-Output ("BOM added: " + $_.Name)
            $count++
        }
    }
Write-Output ("done, fixed " + $count + " file(s)")
