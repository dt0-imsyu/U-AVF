[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$OutputDir,
    [Parameter(Mandatory)][string]$OpenSshDirectory,
    [Parameter(Mandatory)][string]$ClientPublicKey,
    [Parameter(Mandatory)][ValidatePattern('^[a-z0-9_.-]+$')][string]$QaUser
)
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../..'))
$llvm = Join-Path $repo 'tools/toolchains/llvm-mingw-20260826-clean-extract/llvm-mingw-20260826-ucrt-x86_64/bin'
$kits = Join-Path ${env:ProgramFiles(x86)} 'Windows Kits/10/bin/10.0.26100.0/x64'
$cc = Join-Path $llvm 'aarch64-w64-mingw32-clang.exe'
$makecat = Join-Path $kits 'makecat.exe'
$signtool = Join-Path $kits 'signtool.exe'
$infverif = Join-Path $repo 'tools/wdk-nuget/Microsoft.Windows.WDK.x64.10.0.26100.6584/c/tools/10.0.26100.0/x64/infverif.exe'
$thumbprint = '5B34EA0AB968491A57960DB3B3DD000003CB1F1B'
$certificate = Get-Item -LiteralPath "Cert:/CurrentUser/My/$thumbprint"
if (!$certificate.HasPrivateKey) { throw 'The existing U-AVF QA signing key is required.' }
$key = (Get-Content -LiteralPath $ClientPublicKey -Raw).Trim()
if ($key -notmatch '^ssh-ed25519 [A-Za-z0-9+/=]+(?: [^\r\n]+)?$') { throw 'Expected one Ed25519 public key.' }

if (Test-Path -LiteralPath $OutputDir) { throw 'Use a fresh QA extension output directory.' }
$root = (New-Item -ItemType Directory -Path $OutputDir).FullName
$payload = (New-Item -ItemType Directory -Path (Join-Path $root 'package')).FullName
$openSsh = @('sshd.exe', 'sshd-auth.exe', 'sshd-session.exe', 'ssh-keygen.exe', 'ssh-shellhost.exe', 'libcrypto.dll')
foreach ($name in $openSsh) {
    $source = Join-Path $OpenSshDirectory $name
    $signature = Get-AuthenticodeSignature -LiteralPath $source
    if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notmatch 'CN=Microsoft (Windows|Corporation|3rd Party Application Component)(,|$)') {
        throw "Expected a Microsoft-signed OpenSSH component at $source"
    }
    $bytes = [IO.File]::ReadAllBytes($source)
    $pe = [BitConverter]::ToInt32($bytes, 0x3c)
    if ($pe -lt 64 -or $pe + 6 -gt $bytes.Length -or [BitConverter]::ToUInt32($bytes, $pe) -ne 0x4550 -or
        [BitConverter]::ToUInt16($bytes, $pe + 4) -ne 0xaa64) { throw "Expected ARM64: $source" }
    [IO.File]::WriteAllBytes((Join-Path $payload $name), $bytes)
}

& $cc -O2 -municode -Wall -Wextra -Werror -o "$payload/uavf-qa-ssh-provision.exe" "$PSScriptRoot/uavf-qa-ssh-provision.c" -ladvapi32
if ($LASTEXITCODE -ne 0) { throw 'OpenSSH provisioning service build failed.' }
& $cc -O2 -Wall -Wextra -Werror -DUAVF_QA_DIAGNOSTICS=1 -o "$payload/uavf-vkb-relay.exe" "$PSScriptRoot/uavf-vkb-relay.c" -lws2_32 -lbcrypt -ladvapi32 -lwevtapi -lsetupapi -lwintrust -lcrypt32
if ($LASTEXITCODE -ne 0) { throw 'QA relay build failed.' }

# The 1.3.0.11 relay accepts one driver INF under this staging filename.
Copy-Item -LiteralPath "$PSScriptRoot/uavf-qa-ssh-extension.inf" -Destination "$payload/uavfgpu.inf"
[IO.File]::WriteAllText("$payload/qa_authorized_keys", $key + "`n", [Text.Encoding]::ASCII)
@"
Port 40222
AddressFamily inet
ListenAddress 127.0.0.1
HostKey __PROGRAMDATA__/UAVF-QA-SSH/ssh_host_ed25519_key
AuthorizedKeysFile __PROGRAMDATA__/UAVF-QA-SSH/authorized_keys
AllowUsers $($QaUser.ToLowerInvariant())
PubkeyAuthentication yes
AuthenticationMethods publickey
PasswordAuthentication no
DisableForwarding yes
LoginGraceTime 15
MaxAuthTries 3
MaxSessions 4
ClientAliveInterval 30
ClientAliveCountMax 3
Subsystem sftp internal-sftp
"@ | Set-Content -LiteralPath "$payload/uavf_sshd_config" -Encoding Ascii

& $infverif /w "$payload/uavfgpu.inf"
if ($LASTEXITCODE -ne 0) { throw 'The QA extension INF failed validation.' }

foreach ($file in @('uavf-qa-ssh-provision.exe','uavf-vkb-relay.exe')) {
    & $signtool sign /fd SHA256 /s My /sha1 $thumbprint "$payload/$file"
    if ($LASTEXITCODE -ne 0) { throw "QA executable signing failed: $file" }
}
$cdf = Join-Path $root 'uavf-qa-ssh.cdf'
$header = @('[CatalogHeader]','Name=uavfgpu.cat',"ResultDir=$payload",'PublicVersion=0x0000001','CatalogVersion=2',
            'HashAlgorithms=SHA256','PageHashes=false','EncodingType=0x00010001','CATATTR1=0x10010001:OSAttr:2:10.0','', '[CatalogFiles]')
$members = Get-ChildItem -LiteralPath $payload -File | Sort-Object Name | ForEach-Object { "<HASH>$($_.Name)=$($_.FullName)" }
Set-Content -LiteralPath $cdf -Value ($header + $members) -Encoding Ascii
& $makecat $cdf
if ($LASTEXITCODE -ne 0) { throw 'QA extension catalog generation failed.' }
& $signtool sign /fd SHA256 /s My /sha1 $thumbprint "$payload/uavfgpu.cat"
if ($LASTEXITCODE -ne 0) { throw 'QA extension catalog signing failed.' }
Write-Output $payload
