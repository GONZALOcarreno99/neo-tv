# Quita NEO PC: tarea, cuenta NeoPC, reserva del puerto, regla de firewall y configuracion en la TV.
$sys = Join-Path $env:SystemRoot "System32"
$dir = "C:\ProgramData\NeoPC"
$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) { $adb = Get-ChildItem "$env:LOCALAPPDATA\Microsoft\WinGet\Packages\Google.PlatformTools_*\platform-tools\adb.exe" -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName }
$ip  = if (Test-Path "$dir\tv.txt") { (Get-Content "$dir\tv.txt" -Raw).Trim() } else { Read-Host "IP de la TV (Enter para saltar)" }
$tv  = "${ip}:5555"
Stop-ScheduledTask -TaskName "NEO PC" -ErrorAction SilentlyContinue
Unregister-ScheduledTask -TaskName "NEO PC" -Confirm:$false -ErrorAction SilentlyContinue
Remove-NetFirewallRule -DisplayName "NEO PC (8687)" -ErrorAction SilentlyContinue
& "$sys\netsh.exe" http delete urlacl url=http://+:8687/ 2>$null | Out-Null
Remove-LocalUser -Name "NeoPC" -ErrorAction SilentlyContinue
Remove-ItemProperty -Path "HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Winlogon\SpecialAccounts\UserList" -Name "NeoPC" -ErrorAction SilentlyContinue
if ($adb -and $ip) {
    & $adb connect $tv | Out-Null
    & $adb -s $tv shell "am start-foreground-service -n com.gonzalo.neolauncher/.WebRemoteService -a com.gonzalo.neolauncher.PC --es do forget"
    & $adb -s $tv shell "rm -f /sdcard/Android/data/com.gonzalo.neolauncher/files/pc.txt /sdcard/Android/data/com.gonzalo.neolauncher/files/pc_public.txt /sdcard/Android/data/com.gonzalo.neolauncher/files/pc_result.txt"
} else { Write-Host "Sin adb o sin IP: la configuracion de la PC queda guardada en la TV." }
Remove-Item "$dir\clave.txt", "$dir\tv.txt" -Force -ErrorAction SilentlyContinue
Write-Host "NEO PC desinstalado (la carpeta C:\ProgramData\NeoPC queda con los scripts; la carpeta C:\Users\NeoPC se puede borrar a mano)."
Read-Host "Enter para cerrar"
