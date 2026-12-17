$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    if (-not (Test-Path 'backend/pom.xml')) { throw 'EventHub backend/pom.xml not found.' }
    [xml]$pom = Get-Content 'backend/pom.xml' -Raw
    if (-not ($pom.project.profiles.profile | Where-Object { $_.id -eq 'coverage-gate' })) { throw 'R3 coverage-gate profile not found. Preserve the R3 pom.xml.' }
    & mvn -f backend/pom.xml '-Pcoverage-gate' clean verify
    $code = $LASTEXITCODE
    $csv = 'backend/target/site/jacoco/jacoco.csv'
    if (Test-Path $csv) {
        $rows = @(Import-Csv $csv)
        Write-Host "`nCLASS-WISE COVERAGE"
        $rows | Select-Object CLASS,LINE_MISSED,LINE_COVERED,INSTRUCTION_MISSED,INSTRUCTION_COVERED,BRANCH_MISSED,BRANCH_COVERED | Format-Table -AutoSize
        foreach ($metric in @('LINE','INSTRUCTION','BRANCH','METHOD')) {
            $covered = ($rows | ForEach-Object { [long]$_."${metric}_COVERED" } | Measure-Object -Sum).Sum
            $missed = ($rows | ForEach-Object { [long]$_."${metric}_MISSED" } | Measure-Object -Sum).Sum
            if (($covered + $missed) -gt 0) { Write-Host ("{0}: {1}/{2} = {3:F2}%" -f $metric,$covered,($covered+$missed),(100*$covered/($covered+$missed))) }
        }
        Write-Host ('HTML REPORT: ' + (Resolve-Path 'backend/target/site/jacoco/index.html').Path)
    } else { Write-Warning 'No coverage report generated. Resolve test or compilation errors first.' }
    if ($code -ne 0) { throw "Maven verify failed ($code). Check the test errors or actual JaCoCo gate result above." }
    if (-not (Test-Path $csv)) { throw 'Build succeeded but JaCoCo report is missing.' }
    $lc = ($rows | ForEach-Object { [long]$_.LINE_COVERED } | Measure-Object -Sum).Sum
    $lm = ($rows | ForEach-Object { [long]$_.LINE_MISSED } | Measure-Object -Sum).Sum
    if (($lc+$lm) -eq 0 -or (100*$lc/($lc+$lm)) -lt 85) { throw '85% Java line coverage has not been reached.' }
    Write-Host 'JAVA TESTS AND 85% LINE COVERAGE GATE PASSED.' -ForegroundColor Green
} finally { Pop-Location }
