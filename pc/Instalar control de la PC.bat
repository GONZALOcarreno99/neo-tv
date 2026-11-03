@echo off
rem Pide permiso de administrador y corre el instalador de NEO PC desde esta carpeta
powershell -NoProfile -Command "Start-Process powershell -Verb RunAs -ArgumentList '-NoProfile -ExecutionPolicy Bypass -File \"%~dp0instalar.ps1\"'"
