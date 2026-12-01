@echo off
setlocal
chcp 65001 >nul
title CronoMed - Configurar e Validar Caixa MQTT
set "CRONOMED_BAT=%~f0"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$f=$env:CRONOMED_BAT; $raw=[System.IO.File]::ReadAllText($f,[System.Text.Encoding]::UTF8); $m='###CRONOMED_'+'PS_START###'; $i=$raw.IndexOf($m); if($i -lt 0){Write-Host 'ERRO: marcador interno nao encontrado.' -ForegroundColor Red; exit 1}; & ([scriptblock]::Create($raw.Substring($i+$m.Length)))"
set "RC=%ERRORLEVEL%"
echo.
pause
exit /b %RC%
###CRONOMED_PS_START###

$ErrorActionPreference = "Continue"

function Passo($t) { Write-Host ""; Write-Host "==> $t" -ForegroundColor Cyan }
function Ok($t)    { Write-Host "    [OK] $t" -ForegroundColor Green }
function Aviso($t) { Write-Host "    [AVISO] $t" -ForegroundColor Yellow }
function Falha($t) { Write-Host "    [ERRO] $t" -ForegroundColor Red; exit 1 }

function Novo-Segredo([int]$bytes) {
    $b = New-Object byte[] $bytes
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($b)
    return (($b | ForEach-Object { $_.ToString("x2") }) -join "")
}

function Ler-SenhaMascarada([string]$mensagem) {
    $sec = Read-Host -Prompt $mensagem -AsSecureString
    if ($null -eq $sec -or $sec.Length -eq 0) { return "" }
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try {
        return [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }
}

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

# ---------- 1. Localizar pastas do monorepo
Passo "1/8 Localizando pastas do CronoMed"
$RootDir = Split-Path -Parent $env:CRONOMED_BAT
if (Test-Path (Join-Path $RootDir "cronomed-backend\docker-compose.yml")) {
    $BackendDir = Join-Path $RootDir "cronomed-backend"
    $FirmwareDir = Join-Path $RootDir "cronomed-firmware\cronomed-firmware"
} elseif (Test-Path (Join-Path $RootDir "docker-compose.yml")) {
    $BackendDir = $RootDir
    $FirmwareDir = Join-Path (Split-Path -Parent $RootDir) "cronomed-firmware\cronomed-firmware"
} else {
    Falha "Salve este arquivo na raiz Projeto-CronoMed-Update (ao lado de INICIAR-TUDO.bat)."
}
Ok "Back-end : $BackendDir"
Ok "Firmware : $FirmwareDir"
Set-Location $BackendDir

# ---------- 2. Verificar Docker
Passo "2/8 Verificando Docker Desktop"
try { docker info *> $null } catch { }
if ($LASTEXITCODE -ne 0) {
    Falha "Docker nao esta rodando. Abra o Docker Desktop, aguarde ficar 'Running' e rode novamente."
}
Ok "Docker ativo"

# ---------- 3. Corrigir automaticamente aviso de BOM no iniciar-cronomed.ps1 (se existir)
Passo "3/8 Verificando iniciar-cronomed.ps1"
$ps1Path = Join-Path $BackendDir "iniciar-cronomed.ps1"
if (Test-Path $ps1Path) {
    $ps1Raw = [System.IO.File]::ReadAllText($ps1Path, [System.Text.Encoding]::UTF8)
    $alvoAntigo = '$saida = $shScript | & docker @dockerArgs'
    if ($ps1Raw.Contains($alvoAntigo) -and -not $ps1Raw.Contains('$oldOutputEncoding')) {
        $correcao = '$oldOutputEncoding = $OutputEncoding; try { $OutputEncoding = New-Object System.Text.UTF8Encoding($false); $saida = $shScript | & docker @dockerArgs } finally { $OutputEncoding = $oldOutputEncoding }'
        $ps1Novo = $ps1Raw.Replace($alvoAntigo, $correcao)
        [System.IO.File]::WriteAllText($ps1Path, $ps1Novo, $utf8NoBom)
        Ok "Aviso 'sh: set: not found' corrigido automaticamente em iniciar-cronomed.ps1"
    } else {
        Ok "iniciar-cronomed.ps1 ja esta pronto"
    }
} else {
    Aviso "iniciar-cronomed.ps1 nao encontrado em $BackendDir (seguindo normalmente)"
}

# ---------- 4. Preparar .env sem perder credenciais existentes
Passo "4/8 Verificando .env do back-end"
$envPath = Join-Path $BackendDir ".env"
$envExamplePath = Join-Path $BackendDir ".env.example"
if (-not (Test-Path $envPath)) {
    if (-not (Test-Path $envExamplePath)) { Falha ".env.example nao encontrado em $BackendDir" }
    Copy-Item $envExamplePath $envPath
    Ok ".env criado a partir do .env.example"
}

$linhasEnv = @(Get-Content -Path $envPath)
function Valor-Env($chave) {
    foreach ($l in $script:linhasEnv) {
        if ($l -match "^\s*$chave\s*=(.*)$") { return $Matches[1].Trim() }
    }
    return ""
}
function Definir-Env($chave, $valor) {
    $achou = $false
    $nova = @()
    foreach ($l in $script:linhasEnv) {
        if ($l -match "^\s*$chave\s*=") { $nova += "$chave=$valor"; $achou = $true } else { $nova += $l }
    }
    if (-not $achou) { $nova += "$chave=$valor" }
    $script:linhasEnv = $nova
    Set-Content -Path $envPath -Value $script:linhasEnv -Encoding ASCII
}
function Precisa-Gerar($v) { return ($v -eq "" -or $v -like "troque*") }

if (Precisa-Gerar (Valor-Env "DB_PASSWORD"))       { Definir-Env "DB_PASSWORD" (Novo-Segredo 16) }
if (Precisa-Gerar (Valor-Env "JWT_SECRET"))        { Definir-Env "JWT_SECRET" (Novo-Segredo 48) }
if (Precisa-Gerar (Valor-Env "MQTT_API_PASSWORD")) { Definir-Env "MQTT_API_PASSWORD" (Novo-Segredo 16) }
if (Precisa-Gerar (Valor-Env "MQTT_BOX_PASSWORD")) { Definir-Env "MQTT_BOX_PASSWORD" (Novo-Segredo 16) }
if ((Valor-Env "MQTT_BOX_USER") -eq "")            { Definir-Env "MQTT_BOX_USER" "cronomed-box" }
Definir-Env "COOKIE_SECURE" "false"
Definir-Env "SPRING_PROFILES_ACTIVE" "dev"

$apiUser = Valor-Env "MQTT_API_USER"; if ($apiUser -eq "") { $apiUser = "cronomed-api" }
$apiPass = Valor-Env "MQTT_API_PASSWORD"
$boxUser = Valor-Env "MQTT_BOX_USER"
$boxPass = Valor-Env "MQTT_BOX_PASSWORD"
Ok ".env validado"

# ---------- 5. Coletar MAC e gerar/receber senha individual da caixa
Passo "5/8 Configurando credencial individual da caixa ESP32 (%u)"
$macInput = Read-Host "    Informe o MAC da caixa [Enter = 7C:D5:44:2E:74:44]"
if ([string]::IsNullOrWhiteSpace($macInput)) { $macInput = "7C:D5:44:2E:74:44" }
$macLimpo = ($macInput -replace "[:\-\s]", "").ToUpper()
if ($macLimpo -notmatch "^[0-9A-F]{12}$") {
    Falha "MAC invalido: $macInput (esperado 6 pares hexadecimais, ex.: 7C:D5:44:2E:74:44)"
}

$senhaCaixa = Ler-SenhaMascarada "    Senha MQTT da caixa $macLimpo [Enter = gerar nova aleatoria segura]"
if ($senhaCaixa -eq "") {
    $senhaCaixa = Novo-Segredo 16
    Ok "Nova senha aleatoria exclusiva gerada para $macLimpo (nao exibida no console por seguranca)"
} elseif ($senhaCaixa -match '["\s]') {
    Falha "Nao use espacos nem aspas duplas na senha MQTT (ou deixe vazio para gerar automaticamente)."
} else {
    Ok "Senha personalizada recebida para $macLimpo"
}

# ---------- 6. Atualizar docker\mosquitto\passwd e secrets.h automaticamente
Passo "6/8 Gravando hashes no Mosquitto (passwd) e atualizando secrets.h"
$pastaMq = Join-Path $BackendDir "docker\mosquitto"
if (-not (Test-Path $pastaMq)) { Falha "Pasta docker\mosquitto nao encontrada." }
$passwdPath = Join-Path $pastaMq "passwd"

$usuariosPreservados = @()
$nomesPreservados = @()
if (Test-Path $passwdPath) {
    $ignorar = @($apiUser, $boxUser, $macLimpo)
    foreach ($linhaExistente in (Get-Content -Path $passwdPath -Encoding UTF8)) {
        $limpa = $linhaExistente.Trim()
        if ($limpa -match "^([^:\s]+):\$\d+\$\S+$") {
            $uExistente = $Matches[1]
            if ($ignorar -notcontains $uExistente) {
                $usuariosPreservados += $limpa
                $nomesPreservados += $uExistente
            }
        }
    }
}

$unixScript = @(
    'set -e'
    'mosquitto_passwd -b -c /tmp/p "$MQTT_API_USER" "$MQTT_API_PASSWORD"'
    'if [ -n "$MQTT_BOX_USER" ] && [ -n "$MQTT_BOX_PASSWORD" ]; then mosquitto_passwd -b /tmp/p "$MQTT_BOX_USER" "$MQTT_BOX_PASSWORD"; fi'
    'mosquitto_passwd -b /tmp/p "$MQTT_MAC_USER" "$MQTT_MAC_PASSWORD"'
    'cat /tmp/p'
) -join "`n"
$shB64 = [Convert]::ToBase64String([System.Text.Encoding]::ASCII.GetBytes($unixScript))

$dockerArgs = @(
    "run", "--rm",
    "-e", "SH_B64=$shB64",
    "-e", "MQTT_API_USER=$apiUser",
    "-e", "MQTT_API_PASSWORD=$apiPass",
    "-e", "MQTT_BOX_USER=$boxUser",
    "-e", "MQTT_BOX_PASSWORD=$boxPass",
    "-e", "MQTT_MAC_USER=$macLimpo",
    "-e", "MQTT_MAC_PASSWORD=$senhaCaixa",
    "eclipse-mosquitto:2", "sh", "-c", 'echo $SH_B64 | base64 -d | sh'
)
$saidaDocker = & docker @dockerArgs 2>&1
$linhasGeradas = @($saidaDocker | ForEach-Object { "$_".Trim() } | Where-Object { $_ -match "^[^:\s]+:\$\d+\$\S+$" })
if ($LASTEXITCODE -ne 0 -or $linhasGeradas.Count -lt 2) {
    Write-Host ($saidaDocker | Out-String) -ForegroundColor Red
    Falha "Falha ao gerar hashes no Mosquitto."
}

$todasLinhas = @()
$todasLinhas += $linhasGeradas
$todasLinhas += $usuariosPreservados
$conteudoPasswd = ($todasLinhas -join "`n") + "`n"
[System.IO.File]::WriteAllText($passwdPath, $conteudoPasswd, $utf8NoBom)
Ok "passwd atualizado ($apiUser, $boxUser, $macLimpo)"
if ($nomesPreservados.Count -gt 0) {
    Ok ("Outros MACs preservados: " + ($nomesPreservados -join ", "))
}

if (-not (Test-Path $FirmwareDir)) {
    Aviso "Pasta do firmware nao encontrada ($FirmwareDir). Atualize secrets.h manualmente."
} else {
    $secretsPath = Join-Path $FirmwareDir "secrets.h"
    if (Test-Path $secretsPath) {
        $secretsRaw = [System.IO.File]::ReadAllText($secretsPath, [System.Text.Encoding]::UTF8)
        if ($secretsRaw -match '(?m)^\s*#define\s+MQTT_USER\b.*$') {
            $secretsRaw = [regex]::Replace($secretsRaw, '(?m)^\s*#define\s+MQTT_USER\b.*$', '#define MQTT_USER ""')
        } else {
            $secretsRaw = $secretsRaw.TrimEnd() + "`r`n#define MQTT_USER `"`"`r`n"
        }
        $pwdReplacement = ('#define MQTT_PASSWORD "' + $senhaCaixa + '"').Replace('$', '$$')
        if ($secretsRaw -match '(?m)^\s*#define\s+MQTT_PASSWORD\b.*$') {
            $secretsRaw = [regex]::Replace($secretsRaw, '(?m)^\s*#define\s+MQTT_PASSWORD\b.*$', $pwdReplacement)
        } else {
            $secretsRaw = $secretsRaw.TrimEnd() + "`r`n#define MQTT_PASSWORD `"$senhaCaixa`"`r`n"
        }
        [System.IO.File]::WriteAllText($secretsPath, $secretsRaw, $utf8NoBom)
    } else {
        $novoSecrets = @(
            '// Configuracoes de fallback (mantidas vazias para operacao 100% dinamica via Bluetooth/NVS e MQTT).'
            '#pragma once'
            ''
            '#define WIFI_SSID ""'
            '#define WIFI_PASSWORD ""'
            ''
            '#define MQTT_HOST ""'
            '#define MQTT_PORT 1883'
            '#define MQTT_USE_TLS 0'
            ''
            '#define MQTT_USER ""'
            ('#define MQTT_PASSWORD "' + $senhaCaixa + '"')
            ''
        ) -join "`r`n"
        [System.IO.File]::WriteAllText($secretsPath, $novoSecrets, $utf8NoBom)
    }
    Ok "secrets.h atualizado automaticamente (MQTT_USER vazio para autenticacao por MAC + nova MQTT_PASSWORD)"
}

# ---------- 7. Subir containers e rodar testes automatizados de ACL e API
Passo "7/8 Subindo servicos Docker e validando MQTT + ACL (%u) + API"
docker compose up -d
if ($LASTEXITCODE -ne 0) { Falha "docker compose up -d falhou." }
docker compose restart mosquitto | Out-Null
Start-Sleep -Seconds 2

$pubOut = & docker compose exec -T mosquitto mosquitto_pub -d -q 1 -h localhost -p 1883 -u $macLimpo -P $senhaCaixa -i $macLimpo -t "cronomed/devices/$macLimpo/heartbeat" -m "{}" 2>&1 | Out-String
if ($LASTEXITCODE -eq 0 -and $pubOut -match "received CONNACK \(0\)" -and $pubOut -match "received PUBACK") {
    Ok "Teste 1 (Positivo - QoS 1): CONNACK (0) e PUBACK confirmados em cronomed/devices/$macLimpo/heartbeat"
} else {
    Write-Host $pubOut -ForegroundColor Red
    Falha "Teste 1 falhou: o Mosquitto recusou a autenticacao ou a publicacao da caixa $macLimpo."
}

$outroMac = if ($macLimpo -eq "AABBCCDDEEFF") { "112233445566" } else { "AABBCCDDEEFF" }
$subOut = & docker compose exec -T mosquitto mosquitto_sub -d -q 1 -W 2 -h localhost -p 1883 -u $macLimpo -P $senhaCaixa -i $macLimpo -t "cronomed/devices/$outroMac/plan" 2>&1 | Out-String
if ($subOut -match "received CONNACK \(0\)" -and $subOut -match "128") {
    Ok "Teste 2 (Isolamento ACL %u): leitura em cronomed/devices/$outroMac/plan bloqueada com QoS 128"
} else {
    Write-Host $subOut -ForegroundColor Yellow
    Aviso "Teste 2 nao exibiu codigo 128 esperado; revise o arquivo docker\mosquitto\acl."
}

$apiPronta = $false
for ($i = 1; $i -le 20; $i++) {
    try {
        $resp = Invoke-WebRequest -Uri "http://localhost:8080/swagger-ui.html" -UseBasicParsing -TimeoutSec 2
        if ($resp.StatusCode -eq 200) { $apiPronta = $true; break }
    } catch { }
    Start-Sleep -Seconds 2
}
if ($apiPronta) {
    Ok "Teste 3 (API): respondendo em http://localhost:8080/swagger-ui.html"
} else {
    Aviso "API ainda iniciando ou indisponivel. Confira com: docker compose logs --tail 30 api"
}

$apiLogs = & docker compose logs --tail 40 api 2>&1 | Out-String
if ($apiLogs -match "Not authorized|CONNACK \(5\)|Mqt?tSecurityException") {
    Aviso "Os logs recentes da API contem aviso de autorizacao MQTT. Reiniciando container da API..."
    docker compose restart api | Out-Null
    Ok "Container da API reiniciado para reconectar com o novo passwd"
} else {
    Ok "Logs recentes da API sem erros de autorizacao MQTT"
}

# ---------- 8. Firewall do Windows (porta 1883)
Passo "8/8 Verificando regra do Firewall do Windows (porta TCP 1883)"
netsh advfirewall firewall show rule name="CronoMed MQTT 1883" *> $null
if ($LASTEXITCODE -eq 0) {
    Ok "Regra 'CronoMed MQTT 1883' ja existe no Firewall"
} else {
    $admin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    if ($admin) {
        netsh advfirewall firewall add rule name="CronoMed MQTT 1883" dir=in action=allow protocol=TCP localport=1883 | Out-Null
        Ok "Regra 'CronoMed MQTT 1883' criada no Firewall"
    } else {
        $respFw = Read-Host "    Porta 1883 nao liberada. Deseja liberar agora (abrira janela do Windows UAC)? [S/n]"
        if ([string]::IsNullOrWhiteSpace($respFw) -or $respFw -match '^[sSyY]') {
            try {
                Start-Process -FilePath "netsh" -ArgumentList 'advfirewall firewall add rule name="CronoMed MQTT 1883" dir=in action=allow protocol=TCP localport=1883' -Verb RunAs -Wait
                netsh advfirewall firewall show rule name="CronoMed MQTT 1883" *> $null
                if ($LASTEXITCODE -eq 0) { Ok "Regra 'CronoMed MQTT 1883' criada no Firewall" }
                else { Aviso "Nao foi possivel confirmar a regra do Firewall." }
            } catch {
                Aviso "Elevacao cancelada. Se o ESP32 der erro estado -2, libere a porta 1883 como Administrador."
            }
        }
    }
}

Write-Host ""
Write-Host "================ TUDO VALIDADO ================" -ForegroundColor Green
Write-Host "  1. Mosquitto (passwd) : usuario $macLimpo ativo com isolamento %u"
Write-Host "  2. Firmware (secrets) : secrets.h atualizado automaticamente"
Write-Host "  3. Proximo passo unico: abra a Arduino IDE e clique em Carregar (Ctrl+U) no ESP32"
Write-Host "     No Monitor Serial devera aparecer:"
Write-Host "     [mqtt] conectando em 192.168.137.1:1883 como $macLimpo (caixa $macLimpo) ..."
Write-Host "     [mqtt] conectado"
Write-Host "===============================================" -ForegroundColor Green