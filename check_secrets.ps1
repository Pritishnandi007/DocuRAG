# ------------------------------------------------------------------------------
# Pre-Commit / Audit Secrets Scanner
# Scans tracked repository files for accidentally exposed API keys or tokens.
# ------------------------------------------------------------------------------

param(
    [string]$RootPath = "$PSScriptRoot"
)

Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host "  Running Repository Secrets & Credentials Audit" -ForegroundColor Cyan
Write-Host "==========================================================" -ForegroundColor Cyan

$patterns = @(
    @{ Name = "Google/Gemini API Key"; Pattern = 'AIza[0-9A-Za-z\-_]{35}' },
    @{ Name = "OpenAI API Key";        Pattern = 'sk-[a-zA-Z0-9T3BlbkFJ]{20,}' },
    @{ Name = "Generic Private Key";   Pattern = '-----BEGIN (RSA|EC|DSA|OPENSSH) PRIVATE KEY-----' },
    @{ Name = "AWS Access Key ID";     Pattern = 'AKIA[0-9A-Z]{16}' },
    @{ Name = "Hardcoded JWT Token";   Pattern = 'eyJ[A-Za-z0-9-_=]+\.eyJ[A-Za-z0-9-_=]+\.[A-Za-z0-9-_.+/=]+' }
)

$excludeFolders = @("target", "node_modules", ".git", "data", "dist", ".idea", "logs")
$excludeFiles = @(".env", "check_secrets.ps1", "README.md", ".env.example", "package-lock.json")

$files = Get-ChildItem -Path $RootPath -Recurse -File | Where-Object {
    $filePath = $_.FullName
    $fileName = $_.Name

    # Check folder exclusion
    $skipFolder = $false
    foreach ($folder in $excludeFolders) {
        if ($filePath -match "[\\/]$folder([\\/]|$)") {
            $skipFolder = $true
            break
        }
    }
    if ($skipFolder) { return $false }

    # Check file exclusion
    if ($excludeFiles -contains $fileName) { return $false }

    return $true
}

$foundViolations = @()

foreach ($file in $files) {
    $lines = Get-Content $file.FullName -ErrorAction SilentlyContinue
    $lineNum = 0
    foreach ($line in $lines) {
        $lineNum++
        foreach ($p in $patterns) {
            if ($line -match $p.Pattern) {
                # Ignore dummy/placeholder examples
                if ($line -match "dummy|placeholder|your-|example") {
                    continue
                }
                $foundViolations += [PSCustomObject]@{
                    File = $file.FullName.Replace($RootPath, "").TrimStart("\/")
                    Line = $lineNum
                    Type = $p.Name
                    Snippet = $line.Trim()
                }
            }
        }
    }
}

if ($foundViolations.Count -eq 0) {
    Write-Host "`n[SUCCESS] Secrets scan passed cleanly! No sensitive credentials found in tracked files." -ForegroundColor Green
    exit 0
} else {
    Write-Host "`n[FAIL] Found potential secrets exposed in repository files!" -ForegroundColor Red
    $foundViolations | Format-Table -AutoSize
    exit 1
}
