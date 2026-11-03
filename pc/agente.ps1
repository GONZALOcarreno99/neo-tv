# NEO PC: recibe ordenes de la TV (NEO) por la red local para apagar o suspender esta PC.
# Corre como tarea programada "NEO PC" con la cuenta local NeoPC (sin permisos de administrador;
# solo tiene el derecho de apagar el equipo, que Windows da al grupo Usuarios).
# Prender la PC no pasa por aqui: la TV o la tablet mandan un Magic Packet (Wake-on-LAN).
$ErrorActionPreference = "Continue"
$dir  = "C:\ProgramData\NeoPC"
$sys  = Join-Path $env:SystemRoot "System32"     # rutas completas: nada se busca en el PATH
$port = 8687
$key  = (Get-Content "$dir\clave.txt" -Raw).Trim()
$log  = "$dir\logs\agente.log"

function Log($t) {
    try {
        if ((Test-Path $log) -and (Get-Item $log).Length -gt 200KB) { Remove-Item $log -Force }
        Add-Content -Path $log -Value ("{0:yyyy-MM-dd HH:mm:ss}  {1}" -f (Get-Date), $t)
    } catch { }
}

function SameKey($a, $b) {
    # comparacion de tiempo constante
    if ($null -eq $a -or $a.Length -ne $b.Length) { return $false }
    $d = 0
    for ($i = 0; $i -lt $a.Length; $i++) { $d = $d -bor ([int][char]$a[$i] -bxor [int][char]$b[$i]) }
    return $d -eq 0
}

# Suspender: una cuenta normal tiene el derecho de apagar pero desactivado; hay que activarlo antes.
Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public static class NeoPower {
    [StructLayout(LayoutKind.Sequential, Pack = 4)]
    struct TokenPriv { public int Count; public long Luid; public int Attr; }
    [DllImport("kernel32.dll")] static extern IntPtr GetCurrentProcess();
    [DllImport("advapi32.dll", SetLastError = true)] static extern bool OpenProcessToken(IntPtr h, uint access, out IntPtr token);
    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)] static extern bool LookupPrivilegeValue(string sys, string name, out long luid);
    [DllImport("advapi32.dll", SetLastError = true)] static extern bool AdjustTokenPrivileges(IntPtr token, bool disableAll, ref TokenPriv state, int len, IntPtr prev, IntPtr retLen);
    [DllImport("powrprof.dll", SetLastError = true)] static extern bool SetSuspendState(bool hibernate, bool force, bool disableWake);
    public static bool EnableShutdown() {
        IntPtr t;
        if (!OpenProcessToken(GetCurrentProcess(), 0x28, out t)) return false; // ADJUST_PRIVILEGES | QUERY
        TokenPriv tp = new TokenPriv(); tp.Count = 1; tp.Attr = 2;              // SE_PRIVILEGE_ENABLED
        if (!LookupPrivilegeValue(null, "SeShutdownPrivilege", out tp.Luid)) return false;
        return AdjustTokenPrivileges(t, false, ref tp, 0, IntPtr.Zero, IntPtr.Zero) && Marshal.GetLastWin32Error() == 0;
    }
    public static bool Suspend() { EnableShutdown(); return SetSuspendState(false, false, false); }
}
"@

$who  = & "$sys\whoami.exe"
$priv = (& "$sys\whoami.exe" /priv | Select-String "SeShutdownPrivilege") -ne $null
Log "agente iniciado en el puerto $port como $who (derecho de apagar: $(if ($priv) { 'si' } else { 'NO' }))"

$lastBad = @{}   # una linea de registro por equipo y por minuto ante claves incorrectas

$l = New-Object System.Net.HttpListener
$l.Prefixes.Add("http://+:$port/")
$l.Start()

while ($l.IsListening) {
    try { $ctx = $l.GetContext() } catch { Start-Sleep 1; continue }
    $req  = $ctx.Request; $res = $ctx.Response
    $from = "$($req.RemoteEndPoint.Address)"   # se guarda ya: despues de responder no esta disponible
    $path = $req.Url.AbsolutePath
    $code = 200; $msg = "ok"; $act = $null
    if ($path -eq "/ping") {
        $msg = "NEO PC"
    } elseif (-not (SameKey $req.QueryString["k"] $key)) {
        # sin espera: la clave es de 192 bits, adivinarla es imposible, y esperar trababa al agente
        $code = 403; $msg = "clave incorrecta"
        $now = Get-Date
        if (-not $lastBad.ContainsKey($from) -or ($now - $lastBad[$from]).TotalSeconds -ge 60) {
            Log "clave incorrecta desde $from"
            $lastBad[$from] = $now
        }
        if ($lastBad.Count -gt 200) { $lastBad.Clear() }
    } elseif ($path -eq "/off") {
        $msg = "Listo, la PC se apaga en 15 segundos"; $act = "off"
    } elseif ($path -eq "/sleep") {
        $msg = "Listo, la PC se suspende"; $act = "sleep"
    } elseif ($path -eq "/cancel") {
        & "$sys\shutdown.exe" /a 2>$null | Out-Null
        $msg = "Apagado cancelado"; $act = "cancel"
    } else {
        $code = 404; $msg = "no existe"
    }
    try {
        $b = [Text.Encoding]::UTF8.GetBytes($msg)
        $res.StatusCode = $code
        $res.ContentType = "text/plain; charset=utf-8"
        $res.OutputStream.Write($b, 0, $b.Length)
        $res.Close()
    } catch { }
    if ($act) { Log "orden '$act' desde $from" }
    if ($act -eq "off") {
        & "$sys\shutdown.exe" /s /t 15 /c "Apagado pedido desde NEO (iPhone/tablet). Para cancelar: shutdown /a"
    } elseif ($act -eq "sleep") {
        Start-Sleep 1
        if (-not [NeoPower]::Suspend()) { Log "no se pudo suspender (error $([Runtime.InteropServices.Marshal]::GetLastWin32Error()))" }
    }
}
