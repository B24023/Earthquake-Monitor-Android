param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$JavaHome = $env:JAVA_HOME
)

$ErrorActionPreference = 'Stop'

if (-not $Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (-not $Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (-not $JavaHome) { $JavaHome = Join-Path $env:ProgramFiles 'Android\Android Studio\jbr' }

$platform = Get-ChildItem -Path (Join-Path $Sdk 'platforms\android-*') -Directory |
    Where-Object { $_.Name -match '^android-([0-9]+(?:\.[0-9]+)?)$' -and
        [decimal]$Matches[1] -ge 36 -and (Test-Path -LiteralPath (Join-Path $_.FullName 'android.jar')) } |
    Sort-Object { [decimal]($_.Name -replace '^android-') } -Descending |
    Select-Object -First 1
$tools = Get-ChildItem -Path (Join-Path $Sdk 'build-tools\*') -Directory |
    Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' -and [version]$_.Name -ge [version]'36.0.0' } |
    Sort-Object { [version]$_.Name } -Descending |
    Select-Object -First 1

if (-not $platform -or -not $tools) {
    throw 'Install Android SDK Platform API 36 or newer and Android SDK Build-Tools 36.0.0 or newer.'
}

$javaBin = Join-Path $JavaHome 'bin'
$java = Join-Path $javaBin 'java.exe'
$javac = Join-Path $javaBin 'javac.exe'
$keytool = Join-Path $javaBin 'keytool.exe'
if (-not (Test-Path -LiteralPath $javac)) { throw 'Set JAVA_HOME to a JDK 17 or newer.' }

function Invoke-BuildTool([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$(Split-Path -Leaf $Executable) failed with exit code $LASTEXITCODE."
    }
}

$androidJar = Join-Path $platform.FullName 'android.jar'
$aapt2 = Join-Path $tools.FullName 'aapt2.exe'
$d8 = Join-Path $tools.FullName 'lib\d8.jar'
$apksigner = Join-Path $tools.FullName 'lib\apksigner.jar'
$zipalign = Join-Path $tools.FullName 'zipalign.exe'
$project = Split-Path -Parent $PSScriptRoot
$buildDir = Join-Path $PSScriptRoot 'build'
$work = Join-Path $buildDir ([Guid]::NewGuid().ToString('N'))
$classes = Join-Path $work 'classes'
$generated = Join-Path $work 'generated'
$dependencyDir = Join-Path $buildDir 'dependencies'

function Get-VerifiedJar([string]$Artifact, [string]$Sha256) {
    $name = Split-Path -Leaf $Artifact
    $cached = Join-Path $dependencyDir $name
    if (-not (Test-Path -LiteralPath $cached)) {
        $download = Join-Path $work $name
        Invoke-WebRequest -UseBasicParsing -Uri "https://repo.maven.apache.org/maven2/$Artifact" -OutFile $download -TimeoutSec 30
        if ((Get-FileHash -LiteralPath $download).Hash -ne $Sha256) { throw "Unexpected checksum for $name" }
        Copy-Item -LiteralPath $download -Destination $cached
    }
    if ((Get-FileHash -LiteralPath $cached).Hash -ne $Sha256) { throw "Unexpected checksum for $name" }
    return $cached
}

try {
    [void][IO.Directory]::CreateDirectory($classes)
    [void][IO.Directory]::CreateDirectory($generated)
    [void][IO.Directory]::CreateDirectory($dependencyDir)
    $websocket = Get-VerifiedJar 'org/java-websocket/Java-WebSocket/1.6.0/Java-WebSocket-1.6.0.jar' 'EAE29213E4F16515639C28957200F011B3967FFFCADA1962CF0255D24919C22F'
    $slf4j = Get-VerifiedJar 'org/slf4j/slf4j-api/2.0.13/slf4j-api-2.0.13.jar' 'E7C2A48E8515BA1F49FA637D57B4E2F590B3F5BD97407AC699C3AA5EFB1204A9'
    $dependencies = @($websocket, $slf4j)
    $resources = Join-Path $work 'resources.zip'
    $unsigned = Join-Path $work 'unsigned.apk'
    $aligned = Join-Path $work 'aligned.apk'
    $signed = Join-Path $work 'signed.apk'
    $manifest = Join-Path $PSScriptRoot 'AndroidManifest.xml'
    Invoke-BuildTool $aapt2 @('compile', '--dir', (Join-Path $PSScriptRoot 'res'), '-o', $resources)
    Invoke-BuildTool $aapt2 @('link', '-I', $androidJar, '--manifest', $manifest, '--java', $generated,
        '-o', $unsigned, $resources)

    $sources = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'src'), (Join-Path $PSScriptRoot 'src-local'), $generated -Recurse -Filter '*.java' -File |
        Select-Object -ExpandProperty FullName)
    $classpath = (@($androidJar) + $dependencies) -join [IO.Path]::PathSeparator
    Invoke-BuildTool $javac (@('--release', '11', '-encoding', 'UTF-8', '-classpath', $classpath, '-d', $classes) + $sources)
    $classFiles = @(Get-ChildItem -LiteralPath $classes -Recurse -Filter '*.class' -File |
        Select-Object -ExpandProperty FullName)
    Invoke-BuildTool $java (@('-cp', $d8, 'com.android.tools.r8.D8', '--lib', $androidJar,
        '--min-api', '26', '--output', $work) + $classFiles + $dependencies)

    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $apk = [IO.Compression.ZipFile]::Open($unsigned, [IO.Compression.ZipArchiveMode]::Update)
    try {
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $apk, (Join-Path $work 'classes.dex'), 'classes.dex')
        $manifestXml = [xml]([IO.File]::ReadAllText($manifest))
        $versionName = $manifestXml.DocumentElement.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
        $version = [Net.WebUtility]::HtmlEncode($versionName)
        $index = [IO.File]::ReadAllText((Join-Path $project 'index.html'))
        $regionHelp = '<p style="font-size: .7rem">登録した地域に津波警報・注意報が出ると、警告画面を表示します。</p>'
        $settings = '<p style="font-size: .7rem">v{0} <span class="divider">·</span> <a href="/settings/notifications">通知設定</a> <span class="divider">·</span> <a href="/settings/tsunami-region">地域登録</a></p>' -f $version
        $footer = $regionHelp + [Environment]::NewLine + '                ' + $settings
        $androidIndex = Join-Path $work 'index.html'
        if (-not $index.Contains('<!-- android-footer -->')) { throw 'The monitor page has no Android footer placeholder.' }
        $page = $index.Replace('<!-- android-footer -->', $footer)
        [IO.File]::WriteAllText($androidIndex, $page, [Text.UTF8Encoding]::new($false))
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apk, $androidIndex, 'assets/index.html')
        $webFiles = 'assets/monitor.css', 'assets/monitor.js', 'assets/realtime.js', 'assets/earthquake-news.js', 'assets/tsunami.js', 'assets/tsunami-regions.json', 'assets/land.json', 'assets/weather.css', 'assets/weather.js'
        foreach ($file in $webFiles) {
            [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $apk, (Join-Path $project $file), "assets/$file")
        }

        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $apk, (Join-Path $PSScriptRoot 'licenses\Java-WebSocket.txt'), 'assets/licenses/Java-WebSocket.txt')
        $library = [IO.Compression.ZipFile]::OpenRead($slf4j)
        try {
            $sourceNotice = $library.GetEntry('META-INF/LICENSE.txt').Open()
            $apkNotice = $apk.CreateEntry('assets/licenses/SLF4J.txt').Open()
            try { $sourceNotice.CopyTo($apkNotice) }
            finally {
                $apkNotice.Dispose()
                $sourceNotice.Dispose()
            }
        } finally {
            $library.Dispose()
        }
    } finally {
        $apk.Dispose()
    }
    Invoke-BuildTool $zipalign @('-P', '16', '-f', '4', $unsigned, $aligned)

    $keystore = Join-Path $buildDir 'debug.keystore'
    if (-not (Test-Path -LiteralPath $keystore)) {
        Invoke-BuildTool $keytool @('-genkeypair', '-keystore', $keystore, '-storepass', 'android',
            '-keypass', 'android', '-alias', 'androiddebugkey', '-dname', 'CN=Android Debug,O=Android,C=US',
            '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000')
    }
    Invoke-BuildTool $java @('-jar', $apksigner, 'sign', '--ks', $keystore, '--ks-pass', 'pass:android',
        '--ks-key-alias', 'androiddebugkey', '--out', $signed, $aligned)
    Invoke-BuildTool $java @('-jar', $apksigner, 'verify', '--verbose', $signed)

    $output = Join-Path $buildDir 'earthquake-monitor.apk'
    Copy-Item -LiteralPath $signed -Destination $output -Force
    Write-Output $output
} finally {
    if (Test-Path -LiteralPath $work -PathType Container) {
        $resolved = (Resolve-Path -LiteralPath $work).ProviderPath
        if ([IO.Path]::GetDirectoryName($resolved) -ne (Resolve-Path -LiteralPath $buildDir).ProviderPath) {
            throw "Unexpected build directory: $resolved"
        }
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
