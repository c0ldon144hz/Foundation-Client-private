[CmdletBinding()]
param(
    [string]$Path = (Join-Path $env:LOCALAPPDATA 'InjectableClient\client.properties'),
    [ValidateRange(1024,65535)][int]$Port = 43127
)
$ErrorActionPreference = 'Stop'
$fullPath = [IO.Path]::GetFullPath($Path)
if (Test-Path -LiteralPath $fullPath) {
    Write-Host "Configuration already exists: $fullPath (kept existing secret)."
    return
}
$parent = Split-Path $fullPath -Parent
New-Item -ItemType Directory -Path $parent -Force | Out-Null
$bytes = New-Object byte[] 32
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
$token = ([BitConverter]::ToString($bytes)).Replace('-','').ToLowerInvariant()
$acl = New-Object Security.AccessControl.FileSecurity
$acl.SetAccessRuleProtection($true, $false)
$identity = [Security.Principal.WindowsIdentity]::GetCurrent().User
$acl.SetOwner($identity)
$acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($identity, 'FullControl', 'Allow')))
$content = [Text.Encoding]::ASCII.GetBytes("# Shared local connection settings. Keep this file private.`nport=$Port`ntoken=$token`n")
# CreateNew prevents accidental overwrite; install the ACL before writing the secret.
$file = [IO.File]::Open($fullPath, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
try {
    $file.SetLength(0)
} finally { $file.Dispose() }
try {
    Set-Acl -LiteralPath $fullPath -AclObject $acl
    $applied = Get-Acl -LiteralPath $fullPath
    $rules = $applied.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])
    if (!$applied.AreAccessRulesProtected -or $rules.Count -ne 1 -or
        $rules[0].IdentityReference.Value -ne $identity.Value -or
        $rules[0].AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow) {
        throw 'Could not verify private configuration permissions; no secret was written.'
    }
    [IO.File]::WriteAllBytes($fullPath, $content)
} catch {
    # This invocation created the file, so a failed initialization can remove it safely.
    Remove-Item -LiteralPath $fullPath -Force
    throw
} finally {
    [Array]::Clear($bytes, 0, $bytes.Length)
    [Array]::Clear($content, 0, $content.Length)
}
Write-Host "Created private configuration: $fullPath"
Write-Host "Endpoint: 127.0.0.1:$Port. The secret is not printed."
