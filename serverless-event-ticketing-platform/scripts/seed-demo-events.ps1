$ErrorActionPreference = 'Stop'
$env:AWS_PROFILE = 'capstone'
$env:AWS_DEFAULT_REGION = 'ap-southeast-2'
$env:AWS_PAGER = ''
$account = aws sts get-caller-identity --query Account --output text
if ($LASTEXITCODE -ne 0 -or "$account".Trim() -ne '493634523912') { throw 'Wrong AWS account or expired session. Check capstone login.' }

# Fictional events for the EventHub demo, not real listings.
$events = @(
    @{ id='demo-2027-music'; title='Bengaluru Music Festival (Demo)'; category='Concert'; venue='Palace Grounds, Bengaluru'; start='2027-01-23T13:30:00Z'; price=999 },
    @{ id='demo-2027-cricket'; title='Bengaluru Cricket Night (Demo)'; category='Sports'; venue='Bengaluru Cricket Arena'; start='2027-02-06T13:30:00Z'; price=799 },
    @{ id='demo-2027-comedy'; title='Stand-Up Comedy Live (Demo)'; category='Comedy'; venue='Koramangala Comedy Hall, Bengaluru'; start='2027-02-13T14:00:00Z'; price=499 },
    @{ id='demo-2027-electronic'; title='Electronic Music Experience (Demo)'; category='Concert'; venue='Bengaluru Live Arena'; start='2027-02-20T14:30:00Z'; price=1499 },
    @{ id='demo-2027-football'; title='Bengaluru Football Cup (Demo)'; category='Sports'; venue='Bengaluru Sports Arena'; start='2027-03-06T12:30:00Z'; price=599 },
    @{ id='demo-2027-theatre'; title='An Evening of Theatre (Demo)'; category='Theatre'; venue='Bengaluru Arts Theatre'; start='2027-03-13T13:00:00Z'; price=699 }
)
function S([string]$v) { @{ S=$v } }
function N([long]$v) { @{ N=$v.ToString([Globalization.CultureInfo]::InvariantCulture) } }
function Put([string]$table, [hashtable]$item, [string]$condition) {
    @{ Put=@{ TableName=$table; Item=$item; ConditionExpression=$condition } }
}
Write-Host 'Adding 6 fictional events with 48 seats each. Existing records will never be overwritten.'
foreach ($event in $events) {
    $key = @{ eventId=(S $event.id) } | ConvertTo-Json -Compress
    # Use a file for JSON arguments to avoid Windows native command quoting issues.
    $tmp = [IO.Path]::GetTempFileName()
    try {
        [IO.File]::WriteAllText($tmp, $key, [Text.UTF8Encoding]::new($false))
        $raw = aws dynamodb get-item --table-name eventhub-dev-events --key "file://$tmp" --consistent-read --output json
        if ($LASTEXITCODE -ne 0) { throw "Unable to check $($event.id)" }
        $existing = ($raw -join "`n") | ConvertFrom-Json
        if ($null -ne $existing.Item) {
            if ($existing.Item.title.S -ne $event.title) { throw "ID collision: $($event.id). No overwrite attempted." }
            Write-Host "SKIP (already exists): $($event.title)"
            continue
        }
        $items = [System.Collections.Generic.List[object]]::new()
        $items.Add((Put 'eventhub-dev-events' @{
            eventId=(S $event.id); title=(S $event.title); category=(S $event.category);
            venue=(S $event.venue); startAt=(S $event.start); currency=(S 'inr'); status=(S 'PUBLISHED')
        } 'attribute_not_exists(eventId)'))
        foreach ($row in @('A','B','C','D','E','F')) {
            $section = if ($row -in @('A','B')) { 'Premium' } elseif ($row -in @('C','D')) { 'Standard' } else { 'Economy' }
            $rupees = if ($section -eq 'Premium') { $event.price + 500 } elseif ($section -eq 'Standard') { $event.price + 200 } else { $event.price }
            foreach ($number in 1..8) {
                $items.Add((Put 'eventhub-dev-seats' @{
                    eventId=(S $event.id); seatId=(S "$row-$number"); section=(S $section);
                    row=(S $row); number=(S "$number"); priceMinor=(N ($rupees*100)); status=(S 'AVAILABLE'); version=(N 0)
                } 'attribute_not_exists(seatId)'))
            }
        }
        $payload = @{ TransactItems=$items.ToArray() } | ConvertTo-Json -Depth 12 -Compress
        [IO.File]::WriteAllText($tmp, $payload, [Text.UTF8Encoding]::new($false))
        aws dynamodb transact-write-items --cli-input-json "file://$tmp"
        if ($LASTEXITCODE -ne 0) { throw "Atomic seed failed for $($event.id). Rerun safely after resolving error." }
        Write-Host "CREATED: $($event.title) - 48 seats" -ForegroundColor Green
    } finally { Remove-Item -LiteralPath $tmp -Force }
}
$base = 'https://l84nwqisk6.execute-api.ap-southeast-2.amazonaws.com'
$expected = @($events | ForEach-Object { $_.id })
$missing = $expected
for ($attempt=1; $attempt -le 8; $attempt++) {
    try {
        $catalog = Invoke-RestMethod -Uri "$base/events" -TimeoutSec 30
        $seen = @($catalog.items | ForEach-Object { $_.eventId })
        $missing = @($expected | Where-Object { $_ -notin $seen })
        if ($missing.Count -eq 0) { break }
    } catch { Write-Warning "Catalog check $attempt failed: $($_.Exception.Message)" }
    Start-Sleep -Seconds 2
}
if ($missing.Count -ne 0) { throw 'Seed writes finished but not all demo events are visible through the public API. Inspect the catalog before retrying.' }
foreach ($id in $expected) {
    $inventory = Invoke-RestMethod -Uri "$base/events/$id/seats" -TimeoutSec 30
    if (@($inventory.items).Count -ne 48) { throw "Unexpected seat count for $id" }
    Start-Sleep -Milliseconds 400
}
Write-Host 'SEED VERIFIED: 6 demo events, 288 seats (including any previously booked seats).' -ForegroundColor Green
Write-Host "WEBSITE: $base/"
