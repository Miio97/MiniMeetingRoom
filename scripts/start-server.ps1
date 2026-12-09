# Compatibility command; the complete application server has one entry point.
param([switch]$SkipWebBuild)
& (Join-Path $PSScriptRoot 'start-meeting-server.ps1') -SkipWebBuild:$SkipWebBuild
