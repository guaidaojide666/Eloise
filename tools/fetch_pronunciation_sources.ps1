param([string]$SourceDir = '.gradle/reference/pronunciation')
$ErrorActionPreference = 'Stop'
$modelRevision = 'f40fccda5eda22224e910f13f27dd47ef469a990'
$dictRevision = '74790861f652b15e4ac49015a90074ad62a27690'
$modelBase = "https://huggingface.co/vb223/whisper-base-en-phoneme-ctc/resolve/$modelRevision"
$dictBase = "https://raw.githubusercontent.com/cmusphinx/cmudict/$dictRevision"
$sources = @(
    @('model.safetensors', "$modelBase/model.safetensors", '6bc245a12d7d1ab7963911b9922d257c4758058dd852c7d478a1844167676808'),
    @('gop_regressor.joblib', "$modelBase/gop_regressor.joblib", '9b77ed227aab8a87ab68ff64bd28994929d84f0e8540c6505da262869096898c'),
    @('modeling_whisper_phoneme.py', "$modelBase/modeling_whisper_phoneme.py", '57e9008d7bd14a7cb9b8263693f823c9195c552abca2a885fa9fe8cff66da0d5'),
    @('config.json', "$modelBase/config.json", '25341d3e9ca404e1f50cc757842c73263163e974a9bb4ccb752bda9cf0cc89c0'),
    @('LICENSE', "$modelBase/LICENSE", '282d869ef4f788418aabeed56951cd89d24b0c08d0e2b6c58d48effad27d2add'),
    @('cmudict.dict', "$dictBase/cmudict.dict", '81917843c7f44ce2b094ac63873c2c7a4cf802040792c455ba3ca406891c3d22'),
    @('CMUDICT-LICENSE', "$dictBase/LICENSE", 'bd4ce8e44170a5f9f481310ca85c51de3c4f851a65e679b40e603b143bd3542a')
)
New-Item -ItemType Directory -Force -Path $SourceDir | Out-Null
foreach ($entry in $sources) {
    $target = Join-Path $SourceDir $entry[0]
    if (!(Test-Path -LiteralPath $target) -or (Get-FileHash -LiteralPath $target).Hash.ToLowerInvariant() -ne $entry[2]) {
        Invoke-WebRequest -Uri $entry[1] -OutFile $target
    }
    if ((Get-FileHash -LiteralPath $target).Hash.ToLowerInvariant() -ne $entry[2]) { throw "Source checksum mismatch: $($entry[0])" }
    Write-Output "Verified $($entry[0])"
}
