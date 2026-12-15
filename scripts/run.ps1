param([Parameter(Mandatory)][string]$Script, [Parameter(ValueFromRemainingArguments)]$Rest)
$env:MSYS_NO_PATHCONV = '1'
& 'C:\Program Files\Git\bin\bash.exe' -lc "cd '$PSScriptRoot/..' && ./scripts/$Script $Rest"
exit $LASTEXITCODE
