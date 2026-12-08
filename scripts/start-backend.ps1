$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '../backend')
try {
    & mvn.cmd '-Dmaven.repo.local=.local-cache/maven-repository' '-Dmaven.test.skip=true' package
    if ($LASTEXITCODE -ne 0) { throw '后端打包失败，请检查上方 Maven 输出。' }

    $project = ([xml](Get-Content -LiteralPath 'pom.xml' -Raw -Encoding UTF8)).project
    $jar = Join-Path 'target' "$($project.artifactId)-$($project.version).jar"
    $jdkDirectory = $env:JAVA_HOME
    if (-not $jdkDirectory) {
        # PATH 中的 java.exe 可能是会提前退出的转发程序，直接使用 JVM 报告的安装目录。
        $homeSetting = & {
            $ErrorActionPreference = 'Continue'
            & java.exe -XshowSettings:properties -version 2>&1
        } | Select-String '^\s*java\.home\s*=\s*(.+)$'
        if (-not $homeSetting) { throw '无法定位 Java 安装目录，请设置 JAVA_HOME 后重试。' }
        $jdkDirectory = $homeSetting.Matches[0].Groups[1].Value.Trim()
    }
    $java = Join-Path $jdkDirectory 'bin/java.exe'
    Write-Host '停止后端时按一次 Ctrl+C，等写入完成、进程退出后再关闭终端。'
    & $java -jar $jar
    if ($LASTEXITCODE -notin 0, 130) { throw "后端进程退出，退出码 $LASTEXITCODE。" }
} finally {
    Pop-Location
}
