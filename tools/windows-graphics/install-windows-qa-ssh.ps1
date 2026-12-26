[CmdletBinding()]
param(
    [Parameter(Mandatory)][switch]$ConfirmIsolatedQaGuest,
    [Parameter(Mandatory)][ValidatePattern('^[a-z0-9_.-]+$')][string]$UserName,
    [Parameter(Mandatory)][string]$ClientPublicKey,
    [string]$OpenSshDirectory = "$env:WINDIR\System32\OpenSSH"
)
$ErrorActionPreference = 'Stop'
if (!$ConfirmIsolatedQaGuest) { throw 'This installs a service only on an isolated QA guest.' }
$UserName = $UserName.ToLowerInvariant()
$account = Get-LocalUser -Name $UserName
if (!$account.Enabled) { throw 'The QA account must already exist and be enabled.' }
$administrators = Get-LocalGroupMember -SID 'S-1-5-32-544'
if ($account.SID -notin $administrators.SID) { throw 'The QA account must belong to the local Administrators group.' }
if (Get-Service -Name sshd -ErrorAction SilentlyContinue) { throw 'The guest already has an sshd service.' }

$publicKey = (Get-Content -LiteralPath $ClientPublicKey -Raw).Trim()
if ($publicKey -notmatch '^ssh-ed25519 [A-Za-z0-9+/=]+(?: [^\r\n]+)?$') {
    throw 'Provide a single OpenSSH Ed25519 public key.'
}
$directory = Join-Path $env:ProgramData 'UAVF-QA-SSH'
$config = Join-Path $directory 'sshd_config'
$hostKey = Join-Path $directory 'ssh_host_ed25519_key'
$authorized = Join-Path $directory 'authorized_keys'
$knownHosts = Join-Path $directory 'pc_known_hosts'
if (Test-Path -LiteralPath $directory) { throw 'Inspect the existing QA SSH configuration before provisioning again.' }
New-Item -ItemType Directory -Path $directory | Out-Null
& icacls.exe $directory /inheritance:r /grant:r '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-544:(OI)(CI)F' | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not restrict the QA SSH directory.' }

$bin = Join-Path $directory 'bin'
New-Item -ItemType Directory -Path $bin | Out-Null
$required = @('sshd.exe', 'ssh-keygen.exe', 'ssh-shellhost.exe')
$splitServer = @('sshd-auth.exe', 'sshd-session.exe', 'libcrypto.dll')
foreach ($name in ($required + $splitServer)) {
    $source = Join-Path $OpenSshDirectory $name
    if ($name -notin $required -and !(Test-Path -LiteralPath $source -PathType Leaf)) { continue }
    $binary = Join-Path $bin $name
    Copy-Item -LiteralPath $source -Destination $binary
    $signature = Get-AuthenticodeSignature -LiteralPath $binary
    if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notmatch 'CN=Microsoft (Windows|Corporation|3rd Party Application Component)(,|$)') {
        throw "Expected a Microsoft-signed OpenSSH binary at $source"
    }
}
$sshd = Join-Path $bin 'sshd.exe'
$keygen = Join-Path $bin 'ssh-keygen.exe'

Set-Content -LiteralPath $authorized -Value $publicKey -Encoding Ascii
# Start-Process preserves the empty passphrase argument on Windows PowerShell 5.1.
$keygenResult = Start-Process -FilePath $keygen -ArgumentList ('-q -t ed25519 -N "" -f "{0}"' -f $hostKey) -WindowStyle Hidden -PassThru -Wait
if ($keygenResult.ExitCode -ne 0 -or !(Test-Path -LiteralPath $hostKey)) { throw 'Could not generate the QA SSH host key.' }

$configPath = $config.Replace('\', '/')
$hostKeyPath = $hostKey.Replace('\', '/')
$authorizedPath = $authorized.Replace('\', '/')
@"
Port 40222
ListenAddress 127.0.0.1
HostKey "$hostKeyPath"
AuthorizedKeysFile "$authorizedPath"
AllowUsers $UserName
PubkeyAuthentication yes
AuthenticationMethods publickey
PasswordAuthentication no
AllowAgentForwarding no
AllowTcpForwarding no
PermitTunnel no
X11Forwarding no
LoginGraceTime 15
MaxAuthTries 3
MaxSessions 4
ClientAliveInterval 30
ClientAliveCountMax 3
Subsystem sftp internal-sftp
"@ | Set-Content -LiteralPath $config -Encoding Ascii

& $sshd -t -f $configPath
if ($LASTEXITCODE -ne 0) { throw 'OpenSSH rejected the QA configuration.' }
New-Service -Name sshd -DisplayName 'U-AVF QA OpenSSH' -BinaryPathName ('"{0}" -f "{1}"' -f $sshd, $config) -StartupType Automatic | Out-Null
& sc.exe privs sshd 'SeAssignPrimaryTokenPrivilege/SeTcbPrivilege/SeBackupPrivilege/SeRestorePrivilege/SeImpersonatePrivilege' | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not set the OpenSSH service privileges.' }
Start-Service -Name sshd
$key = (Get-Content -LiteralPath "$hostKey.pub" -Raw).Trim()
Set-Content -LiteralPath $knownHosts -Value "uavf-windows-qa $key" -Encoding Ascii
Write-Output $knownHosts
