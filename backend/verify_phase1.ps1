
# Phase 1 Live Verification Script
# Run this after PostgreSQL is up to verify /register and /login endpoints
# Usage: powershell -ExecutionPolicy Bypass -File verify_phase1.ps1

$baseUrl = "http://localhost:8080"
$timestamp = Get-Date -Format "yyyyMMddHHmmss"
$testEmail = "verify_$timestamp@example.com"

Write-Host "`n========================================" -ForegroundColor Cyan
Write-Host "  RAG Chatbot — Phase 1 Verification" -ForegroundColor Cyan
Write-Host "========================================`n" -ForegroundColor Cyan

# ── Test 1: Register ──────────────────────────────────────────────────────────
Write-Host "TEST 1: POST /api/auth/register" -ForegroundColor Yellow

$registerBody = @{
    name     = "Test User"
    email    = $testEmail
    password = "SecurePass123!"
} | ConvertTo-Json

try {
    $registerResp = Invoke-RestMethod -Uri "$baseUrl/api/auth/register" `
        -Method POST -ContentType "application/json" -Body $registerBody
    Write-Host "  Status: 201 Created ✅" -ForegroundColor Green
    Write-Host "  Token (first 40 chars): $($registerResp.token.Substring(0,40))..." -ForegroundColor Green
    Write-Host "  User ID: $($registerResp.userId)" -ForegroundColor Green
    Write-Host "  Email: $($registerResp.email)" -ForegroundColor Green
    Write-Host "  Role: $($registerResp.role)" -ForegroundColor Green
    $token = $registerResp.token
} catch {
    Write-Host "  FAILED ❌: $_" -ForegroundColor Red
    exit 1
}

# ── Test 2: Duplicate email → 409 ────────────────────────────────────────────
Write-Host "`nTEST 2: Duplicate email → expect 409 Conflict" -ForegroundColor Yellow
try {
    Invoke-RestMethod -Uri "$baseUrl/api/auth/register" `
        -Method POST -ContentType "application/json" -Body $registerBody
    Write-Host "  FAILED ❌: Expected 409 but got 200" -ForegroundColor Red
} catch {
    $statusCode = $_.Exception.Response.StatusCode.value__
    if ($statusCode -eq 409) {
        Write-Host "  Status: 409 Conflict ✅ (duplicate email correctly rejected)" -ForegroundColor Green
    } else {
        Write-Host "  FAILED ❌: Expected 409, got $statusCode" -ForegroundColor Red
    }
}

# ── Test 3: Login ──────────────────────────────────────────────────────────────
Write-Host "`nTEST 3: POST /api/auth/login" -ForegroundColor Yellow
$loginBody = @{
    email    = $testEmail
    password = "SecurePass123!"
} | ConvertTo-Json

try {
    $loginResp = Invoke-RestMethod -Uri "$baseUrl/api/auth/login" `
        -Method POST -ContentType "application/json" -Body $loginBody
    Write-Host "  Status: 200 OK ✅" -ForegroundColor Green
    Write-Host "  Token (first 40 chars): $($loginResp.token.Substring(0,40))..." -ForegroundColor Green
    $loginToken = $loginResp.token
} catch {
    Write-Host "  FAILED ❌: $_" -ForegroundColor Red
    exit 1
}

# ── Test 4: Wrong password → 401 ─────────────────────────────────────────────
Write-Host "`nTEST 4: Wrong password → expect 401 Unauthorized" -ForegroundColor Yellow
$badLoginBody = @{ email = $testEmail; password = "WrongPass!" } | ConvertTo-Json
try {
    Invoke-RestMethod -Uri "$baseUrl/api/auth/login" `
        -Method POST -ContentType "application/json" -Body $badLoginBody
    Write-Host "  FAILED ❌: Expected 401 but got 200" -ForegroundColor Red
} catch {
    $statusCode = $_.Exception.Response.StatusCode.value__
    if ($statusCode -eq 401) {
        Write-Host "  Status: 401 Unauthorized ✅ (wrong password correctly rejected)" -ForegroundColor Green
    } else {
        Write-Host "  FAILED ❌: Expected 401, got $statusCode" -ForegroundColor Red
    }
}

# ── Test 5: Protected endpoint without JWT → 401 ──────────────────────────────
Write-Host "`nTEST 5: Protected endpoint (no JWT) → expect 401" -ForegroundColor Yellow
try {
    Invoke-RestMethod -Uri "$baseUrl/api/documents" -Method GET
    Write-Host "  FAILED ❌: Expected 401 but got 200" -ForegroundColor Red
} catch {
    $statusCode = $_.Exception.Response.StatusCode.value__
    if ($statusCode -eq 401 -or $statusCode -eq 403) {
        Write-Host "  Status: $statusCode ✅ (unauthenticated request correctly rejected)" -ForegroundColor Green
    } else {
        Write-Host "  Status: $statusCode (unexpected)" -ForegroundColor Yellow
    }
}

# ── Test 6: Protected endpoint WITH valid JWT ──────────────────────────────────
Write-Host "`nTEST 6: Protected endpoint (with valid JWT) → expect non-401" -ForegroundColor Yellow
try {
    $headers = @{ "Authorization" = "Bearer $loginToken" }
    $docResp = Invoke-RestMethod -Uri "$baseUrl/api/documents" -Method GET -Headers $headers
    Write-Host "  Status: 200 OK ✅ (JWT accepted)" -ForegroundColor Green
} catch {
    $statusCode = $_.Exception.Response.StatusCode.value__
    if ($statusCode -ne 401 -and $statusCode -ne 403) {
        Write-Host "  Status: $statusCode ✅ (JWT accepted, endpoint may not exist yet)" -ForegroundColor Green
    } else {
        Write-Host "  FAILED ❌: JWT not accepted, got $statusCode" -ForegroundColor Red
    }
}

Write-Host "`n========================================" -ForegroundColor Cyan
Write-Host "  Phase 1 Verification Complete" -ForegroundColor Cyan
Write-Host "========================================`n" -ForegroundColor Cyan
