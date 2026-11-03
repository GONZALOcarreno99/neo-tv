# Instala (o actualiza) NEO PC:
#  - cuenta local "NeoPC" sin permisos de administrador (solo puede apagar/suspender)
#  - permisos de la carpeta, reserva del puerto 8687 para esa cuenta, regla de firewall (red local)
#  - tarea "NEO PC" al iniciar Windows, con rutas completas
#  - le pasa la configuracion a la TV por ADB; NEO la guarda en su almacenamiento privado
# Para quitarlo todo: desinstalar.ps1
# Uso (como administrador):  powershell -ExecutionPolicy Bypass -File instalar.ps1 [-Ip 192.168.1.50]
#   o doble clic en "Instalar control de la PC.bat"
param([string]$Ip)
$ErrorActionPreference = "Stop"
$dir  = "C:\ProgramData\NeoPC"
$sys  = Join-Path $env:SystemRoot "System32"
$ps   = "$sys\WindowsPowerShell\v1.0\powershell.exe"
$user = "NeoPC"
$neoFiles = "/sdcard/Android/data/com.gonzalo.neolauncher/files"

function Ok($t)   { Write-Host "  OK  $t" -ForegroundColor Green }
function Bad($t)  { Write-Host "  !!  $t" -ForegroundColor Red }

# Si algo falla: mostrar el error, volver a arrancar el agente (para no dejar la PC sin control) y esperar
trap {
    Write-Host ""
    Bad "Fallo la instalacion: $($_.Exception.Message)"
    Bad "En la linea $($_.InvocationInfo.ScriptLineNumber): $($_.InvocationInfo.Line.Trim())"
    Start-ScheduledTask -TaskName "NEO PC" -ErrorAction SilentlyContinue
    Write-Host "  (se volvio a arrancar el agente anterior)"
    Read-Host "Enter para cerrar"
    exit 1
}

# adb (Android Platform Tools): en el PATH o donde lo deja winget
$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) { $adb = Get-ChildItem "$env:LOCALAPPDATA\Microsoft\WinGet\Packages\Google.PlatformTools_*\platform-tools\adb.exe" -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName }
if (-not $adb) { throw "no encuentro adb: instala Android Platform Tools (winget install Google.PlatformTools)" }

# IP de la TV: -Ip, la que se uso la vez anterior, o se pregunta
New-Item -ItemType Directory -Force -Path $dir | Out-Null
if (-not $Ip -and (Test-Path "$dir\tv.txt")) { $Ip = (Get-Content "$dir\tv.txt" -Raw).Trim() }
if (-not $Ip) { $Ip = Read-Host "IP de la TV (Ajustes > Red > Wi-Fi en la TV)" }
$Ip = $Ip -replace ':5555$', ''
[IO.File]::WriteAllText("$dir\tv.txt", $Ip)
$tv = "${Ip}:5555"

# 0) parar el agente que este corriendo (libera el puerto)
Stop-ScheduledTask -TaskName "NEO PC" -ErrorAction SilentlyContinue

# copiar los scripts a C:\ProgramData\NeoPC (si se corre desde la carpeta del repo)
if ($PSScriptRoot -and ((Resolve-Path $PSScriptRoot).Path -ne (Resolve-Path $dir).Path)) {
    foreach ($f in "agente.ps1", "instalar.ps1", "desinstalar.ps1") { Copy-Item "$PSScriptRoot\$f" "$dir\$f" -Force }
}

# 1) clave aleatoria (solo la primera vez)
if (-not (Test-Path "$dir\clave.txt")) {
    $bytes = New-Object byte[] 24
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    [IO.File]::WriteAllText("$dir\clave.txt", (-join ($bytes | ForEach-Object { $_.ToString("x2") })))
}
$key = (Get-Content "$dir\clave.txt" -Raw).Trim()

# 2) cuenta NeoPC con contrasena aleatoria larga (nadie la necesita saber: solo la tarea)
$chars = [char[]]"ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789!#%*+-=?"
$rb = New-Object byte[] 40
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($rb)
$pwPlain = "Aa1!" + (-join ($rb | ForEach-Object { $chars[$_ % $chars.Length] }))
$pw = ConvertTo-SecureString $pwPlain -AsPlainText -Force
if (Get-LocalUser -Name $user -ErrorAction SilentlyContinue) {
    Set-LocalUser -Name $user -Password $pw
} else {
    New-LocalUser -Name $user -Password $pw -PasswordNeverExpires -UserMayNotChangePassword -AccountNeverExpires `
        -Description "NEO PC: solo apaga o suspende esta PC" | Out-Null   # Windows: maximo 48 caracteres
}
# grupo Usuarios (S-1-5-32-545): da el derecho de apagar el equipo; NO es administrador
try { Add-LocalGroupMember -SID "S-1-5-32-545" -Member $user -ErrorAction Stop }
catch { if ($_.Exception.GetType().Name -ne "MemberExistsException") { throw } }   # ya era miembro: bien
# derechos de la cuenta: puede correr como tarea; NO puede entrar en pantalla, por Escritorio remoto ni por red
Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
using System.Security.Principal;
public static class NeoLsa {
    [StructLayout(LayoutKind.Sequential)]
    struct LsaString { public ushort Length; public ushort MaximumLength; public IntPtr Buffer; }
    [StructLayout(LayoutKind.Sequential)]
    struct LsaAttr { public int Length; public IntPtr Root; public IntPtr Name; public int Attributes; public IntPtr Sd; public IntPtr Qos; }
    [DllImport("advapi32.dll")] static extern uint LsaOpenPolicy(IntPtr sys, ref LsaAttr attr, int access, out IntPtr h);
    [DllImport("advapi32.dll")] static extern uint LsaAddAccountRights(IntPtr h, byte[] sid, LsaString[] rights, int count);
    [DllImport("advapi32.dll")] static extern int LsaNtStatusToWinError(uint status);
    [DllImport("advapi32.dll")] static extern uint LsaClose(IntPtr h);
    public static int Grant(string account, string right) {
        SecurityIdentifier sid = (SecurityIdentifier)new NTAccount(account).Translate(typeof(SecurityIdentifier));
        byte[] b = new byte[sid.BinaryLength]; sid.GetBinaryForm(b, 0);
        LsaAttr oa = new LsaAttr(); IntPtr h;
        uint st = LsaOpenPolicy(IntPtr.Zero, ref oa, 0x810, out h);   // CREATE_ACCOUNT | LOOKUP_NAMES
        if (st != 0) return LsaNtStatusToWinError(st);
        LsaString[] r = new LsaString[1];
        r[0].Buffer = Marshal.StringToHGlobalUni(right);
        r[0].Length = (ushort)(right.Length * 2); r[0].MaximumLength = (ushort)((right.Length + 1) * 2);
        st = LsaAddAccountRights(h, b, r, 1);
        Marshal.FreeHGlobal(r[0].Buffer); LsaClose(h);
        return st == 0 ? 0 : LsaNtStatusToWinError(st);
    }
}
"@
foreach ($right in "SeBatchLogonRight", "SeDenyInteractiveLogonRight", "SeDenyRemoteInteractiveLogonRight", "SeDenyNetworkLogonRight") {
    $err = [NeoLsa]::Grant("$env:COMPUTERNAME\$user", $right)
    if ($err -ne 0) { throw "no se pudo asignar $right a $user (error $err)" }
}

# que no aparezca en la pantalla de inicio de sesion
$ul = "HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Winlogon\SpecialAccounts\UserList"
if (-not (Test-Path $ul)) { New-Item -Path $ul -Force | Out-Null }
New-ItemProperty -Path $ul -Name $user -Value 0 -PropertyType DWord -Force | Out-Null

# 3) permisos: SYSTEM y Administradores todo; NeoPC solo lee los scripts y la clave, y escribe en logs\
New-Item -ItemType Directory -Force -Path "$dir\logs" | Out-Null
& "$sys\icacls.exe" $dir /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "${user}:(OI)(CI)RX" | Out-Null
& "$sys\icacls.exe" "$dir\logs" /grant "${user}:(OI)(CI)M" | Out-Null
if (Test-Path "$dir\agente.log") { Move-Item "$dir\agente.log" "$dir\logs\agente-anterior.log" -Force }

# 4) reservar el puerto 8687 para NeoPC (un usuario normal no puede abrir puertos web sin esto)
& "$sys\netsh.exe" http delete urlacl url=http://+:8687/ 2>$null | Out-Null
& "$sys\netsh.exe" http add urlacl url=http://+:8687/ user="$env:COMPUTERNAME\$user" | Out-Null

# 5) firewall: puerto 8687 solo desde la red de la casa
Remove-NetFirewallRule -DisplayName "NEO PC (8687)" -ErrorAction SilentlyContinue
New-NetFirewallRule -DisplayName "NEO PC (8687)" -Direction Inbound -Protocol TCP -LocalPort 8687 -RemoteAddress LocalSubnet -Action Allow -Profile Any | Out-Null

# 6) tarea al iniciar Windows, como NeoPC, con ruta completa a PowerShell
$a = New-ScheduledTaskAction -Execute $ps -Argument "-NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$dir\agente.ps1`""
$t = New-ScheduledTaskTrigger -AtStartup
$s = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) -StartWhenAvailable
Unregister-ScheduledTask -TaskName "NEO PC" -Confirm:$false -ErrorAction SilentlyContinue
Register-ScheduledTask -TaskName "NEO PC" -Action $a -Trigger $t -Settings $s -User "$env:COMPUTERNAME\$user" -Password $pwPlain -RunLevel Limited | Out-Null
$pwPlain = $null
Start-ScheduledTask -TaskName "NEO PC"
Start-Sleep 6

# 7) datos de esta PC para la TV (NEO los mueve a su almacenamiento privado y borra esta copia)
$nic = Get-NetAdapter -Physical | Where-Object Status -eq Up | Sort-Object { $_.MediaType -ne "802.3" } | Select-Object -First 1
$ip  = (Get-NetIPAddress -InterfaceIndex $nic.ifIndex -AddressFamily IPv4 | Select-Object -First 1).IPAddress
$tmp = Join-Path $env:TEMP "neo_pc.txt"
[IO.File]::WriteAllText($tmp, "mac=$($nic.MacAddress -replace '-',':')`nip=$ip`nport=8687`nkey=$key`n")
$ErrorActionPreference = "Continue"
& $adb connect $tv | Out-Null
& $adb -s $tv push $tmp "$neoFiles/pc.txt" 2>$null | Out-Null
$pushed = $LASTEXITCODE -eq 0
Remove-Item $tmp -Force
& $adb -s $tv shell "am start-foreground-service -n com.gonzalo.neolauncher/.WebRemoteService -a com.gonzalo.neolauncher.PC --es do import" | Out-Null
Start-Sleep 2
$left = "$(& $adb -s $tv shell "ls $neoFiles/pc.txt 2>/dev/null")".Trim()     # vacio = NEO ya la movio (bien)
$pub  = "$(& $adb -s $tv shell "cat $neoFiles/pc_public.txt 2>/dev/null")"

# 8) resumen
Write-Host ""
$task = Get-ScheduledTask "NEO PC"
if ($task.State -eq "Running") { Ok "Tarea NEO PC corriendo como $($task.Principal.UserId)" } else { Bad "Tarea NEO PC: $($task.State)" }
try { $p = (Invoke-WebRequest -UseBasicParsing "http://${ip}:8687/ping" -TimeoutSec 5).Content; Ok "Agente responde ($p) en ${ip}:8687" } catch { Bad "El agente no responde" }
$last = Get-Content "$dir\logs\agente.log" -Tail 1 -ErrorAction SilentlyContinue
if ($last -match "derecho de apagar: si") { Ok "La cuenta NeoPC puede apagar/suspender" } else { Bad "Revisar registro: $last" }
if ($pushed -and -not $left -and $pub -match "mac=") { Ok "TV configurada (clave guardada en privado; copia publica sin clave)" }
elseif ($pushed) { Bad "TV: la configuracion llego pero NEO no la movio todavia (actualiza NEO)" }
else { Bad "TV: no se pudo enviar la configuracion (TV sin red?)" }
Write-Host ""
Read-Host "Listo. Enter para cerrar"
