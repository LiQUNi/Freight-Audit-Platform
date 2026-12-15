$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
New-Item -ItemType Directory -Path tools -Force | Out-Null
if(-not(Test-Path tools/en-ner-person.bin)) {
    try {Invoke-WebRequest 'https://downloads.sourceforge.net/project/opennlp/models-1.5/en-ner-person.bin' -OutFile tools/en-ner-person.bin}
    catch {Invoke-WebRequest 'https://nightlies.apache.org/opennlp/models-1.5/en-ner-person.bin' -OutFile tools/en-ner-person.bin}
}
if((Get-FileHash tools/en-ner-person.bin -Algorithm SHA256).Hash -ne '687A9263D96B37FCED707C9F2AC0560F9EDAF54658856395555901924F64DBE4') {throw 'NER model checksum mismatch'}
Write-Output 'Local English person model is ready.'
