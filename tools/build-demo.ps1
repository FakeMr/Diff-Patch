$ErrorActionPreference = 'Stop'

# 生成演示用的新旧两端 war 包（纯虚构内容，不含任何真实业务代码），用于本地验证与文档截图
$out = Join-Path (Split-Path $PSScriptRoot -Parent) 'demo-data'
$work = Join-Path $env:TEMP 'dp-demo-build'
Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue
Remove-Item $out -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Path $out -Force | Out-Null
New-Item -ItemType Directory -Path $work -Force | Out-Null

$javaHome = $env:JAVA_HOME
if (-not $javaHome -or -not (Test-Path (Join-Path $javaHome 'bin\javac.exe'))) { $javaHome = 'C:\Program Files\Java\jdk1.8.0_301' }
$javac = Join-Path $javaHome 'bin\javac.exe'
$jarTool = Join-Path $javaHome 'bin\jar.exe'

function WT([string]$path, [string]$text) {
    $dir = Split-Path $path -Parent
    if ($dir -and -not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
    [IO.File]::WriteAllText($path, $text, (New-Object System.Text.UTF8Encoding($false)))
}

# ---------------- Java 源码 ----------------
WT "$work\src-v1\com\demo\AppConfig.java" @'
package com.demo;

public final class AppConfig {

    public static final String APP_NAME = "Demo App";
    public static final String API_BASE = "https://api.example.com/v1";
    public static final int TIMEOUT_SECONDS = 10;

    private AppConfig() {
    }

    public static String describe() {
        return APP_NAME + " -> " + API_BASE + " (" + TIMEOUT_SECONDS + "s)";
    }
}
'@

WT "$work\src-v2\com\demo\AppConfig.java" @'
package com.demo;

public final class AppConfig {

    public static final String APP_NAME = "Demo App v2";
    public static final String API_BASE = "https://api.example.com/v2";
    public static final int TIMEOUT_SECONDS = 30;

    private AppConfig() {
    }

    public static String describe() {
        return APP_NAME + " -> " + API_BASE + " (" + TIMEOUT_SECONDS + "s)";
    }
}
'@

foreach ($v in @('v1', 'v2')) {
    WT "$work\src-$v\com\demo\HelloService.java" @'
package com.demo;

public class HelloService {

    public String hello(String name) {
        return "Hello, " + name;
    }
}
'@
}

WT "$work\src-core-v1\com\demo\core\Core.java" @'
package com.demo.core;

public final class Core {

    public static String version() {
        return "1.0.0";
    }
}
'@

WT "$work\src-core-v2\com\demo\core\Core.java" @'
package com.demo.core;

public final class Core {

    public static String version() {
        return "1.2.0";
    }
}
'@

WT "$work\src-utils\com\demo\util\SimpleUtils.java" @'
package com.demo.util;

public final class SimpleUtils {

    public static boolean isBlank(String text) {
        return text == null || text.trim().length() == 0;
    }
}
'@

WT "$work\src-extra\com\demo\extra\Lite.java" @'
package com.demo.extra;

public final class Lite {

    public static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
'@

# ---------------- 编译 ----------------
foreach ($d in @('classes-v1', 'classes-v2', 'core-v1', 'core-v2', 'utils', 'extra')) {
    New-Item -ItemType Directory -Path (Join-Path $work $d) -Force | Out-Null
}
& $javac -encoding UTF-8 -nowarn -d "$work\classes-v1" "$work\src-v1\com\demo\AppConfig.java" "$work\src-v1\com\demo\HelloService.java"
& $javac -encoding UTF-8 -nowarn -d "$work\classes-v2" "$work\src-v2\com\demo\AppConfig.java" "$work\src-v2\com\demo\HelloService.java"
& $javac -encoding UTF-8 -nowarn -d "$work\core-v1" "$work\src-core-v1\com\demo\core\Core.java"
& $javac -encoding UTF-8 -nowarn -d "$work\core-v2" "$work\src-core-v2\com\demo\core\Core.java"
& $javac -encoding UTF-8 -nowarn -d "$work\utils" "$work\src-utils\com\demo\util\SimpleUtils.java"
& $javac -encoding UTF-8 -nowarn -d "$work\extra" "$work\src-extra\com\demo\extra\Lite.java"

# ---------------- jar ----------------
function Make-Jar([string]$classesDir, [string]$target, [string]$title, [string]$version) {
    $staging = "$work\jar-stage-" + [IO.Path]::GetFileNameWithoutExtension($target)
    Copy-Item $classesDir $staging -Recurse -Force
    WT "$staging\META-INF\MANIFEST.MF" ("Manifest-Version: 1.0`r`nImplementation-Title: " + $title + "`r`nImplementation-Version: " + $version + "`r`n`r`n")
    & $jarTool cfM $target -C $staging .
}

Make-Jar "$work\core-v1" "$work\demo-core-1.0.0.jar" 'demo-core' '1.0.0'
Make-Jar "$work\core-v2" "$work\demo-core-1.2.0.jar" 'demo-core' '1.2.0'
Make-Jar "$work\utils" "$work\demo-utils-2.1.0.jar" 'demo-utils' '2.1.0'
Make-Jar "$work\extra" "$work\commons-lite-1.5.jar" 'commons-lite' '1.5'

# ---------------- webapp 内容 ----------------
$htmlV1 = @'
<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8">
  <title>Demo 示例应用</title>
  <link rel="stylesheet" href="css/main.css">
</head>
<body>
  <div class="box">
    <h1>Demo 示例应用</h1>
    <p>这是一个用于演示补丁生成的最简 Web 工程。</p>
    <button id="btn">点我</button>
    <div id="out"></div>
  </div>
  <script src="js/app.js"></script>
</body>
</html>
'@

$htmlV2 = @'
<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8">
  <title>Demo 示例应用 v2</title>
  <link rel="stylesheet" href="css/main.css">
</head>
<body>
  <div class="box">
    <h1>Demo 示例应用 v2</h1>
    <p>这是一个用于演示补丁生成的最简 Web 工程，第二版。</p>
    <button id="btn">点我</button>
    <div id="out"></div>
  </div>
  <script src="js/utils.js"></script>
  <script src="js/app.js"></script>
</body>
</html>
'@

$cssV1 = @'
.box { max-width: 640px; margin: 48px auto; }
.box h1 { color: #2f6fed; font-size: 22px; }
.box button { padding: 8px 16px; border: 1px solid #2f6fed; border-radius: 8px; background: #fff; }
'@

$cssV2 = @'
.box { max-width: 640px; margin: 48px auto; }
.box h1 { color: #16a34a; font-size: 24px; }
.box p { color: #555; font-size: 14px; }
.box button { padding: 8px 16px; border: 1px solid #16a34a; border-radius: 8px; background: #fff; }
'@

$jsV1 = @'
(function () {
	var cfg = {
		greeting: 'Hello',
		count: 1
	};

	function render(text) {
		document.getElementById('out').textContent = text;
	}

	document.getElementById('btn').addEventListener('click', function () {
		render(cfg.greeting + ' x ' + cfg.count);
	});
})();
'@

$jsV2 = @'
(function () {
	var cfg = {
		greeting: 'Hello',
		count: 3
	};

	function render(text) {
		document.getElementById('out').textContent = text;
	}

	document.getElementById('btn').addEventListener('click', function () {
		render(cfg.greeting + ' x ' + cfg.count);
	});

	function reset() {
		document.getElementById('out').textContent = '';
	}

	window.demoReset = reset;
})();
'@

$legacy = @'
/* 旧的工具函数，v2 中已删除 */
function oldHelper(value) {
	return value == null ? '' : String(value);
}
'@

$utilsV2 = @'
/* v2 新增的通用工具 */
function formatSize(bytes) {
	if (bytes < 1024) { return bytes + ' B'; }
	return (bytes / 1024).toFixed(1) + ' KB';
}
'@

$xmlV1 = @'
<?xml version="1.0" encoding="UTF-8"?>
<web-app xmlns="http://java.sun.com/xml/ns/javaee" version="3.0">
  <display-name>Demo App</display-name>
  <welcome-file-list>
    <welcome-file>index.html</welcome-file>
  </welcome-file-list>
</web-app>
'@

$xmlV2 = @'
<?xml version="1.0" encoding="UTF-8"?>
<web-app xmlns="http://java.sun.com/xml/ns/javaee" version="3.0">
  <display-name>Demo App v2</display-name>
  <servlet>
    <servlet-name>hello</servlet-name>
    <servlet-class>com.demo.HelloService</servlet-class>
  </servlet>
  <servlet-mapping>
    <servlet-name>hello</servlet-name>
    <url-pattern>/hello</url-pattern>
  </servlet-mapping>
  <welcome-file-list>
    <welcome-file>index.html</welcome-file>
  </welcome-file-list>
</web-app>
'@

$propV1 = @'
app.name=Demo App
app.timeout=10
app.log.level=info
app.upload.dir=/data/upload
'@

$propV2 = @'
app.name=Demo App v2
app.timeout=30
app.log.level=info
app.upload.dir=/data/upload
'@

$log4j = @'
log4j.rootLogger=INFO, console
log4j.appender.console=org.apache.log4j.ConsoleAppender
log4j.appender.console.layout=org.apache.log4j.PatternLayout
log4j.appender.console.layout.ConversionPattern=%d %p [%c] - %m%n
'@

# ---------- v1 webapp ----------
$w1 = "$work\webapp-v1"
WT "$w1\index.html" $htmlV1
WT "$w1\css\main.css" $cssV1
WT "$w1\js\app.js" $jsV1
WT "$w1\js\legacy.js" $legacy
WT "$w1\WEB-INF\web.xml" $xmlV1
WT "$w1\WEB-INF\classes\app.properties" $propV1
WT "$w1\WEB-INF\classes\log4j.properties" $log4j
Copy-Item "$work\classes-v1\com" "$w1\WEB-INF\classes\com" -Recurse -Force
New-Item -ItemType Directory -Path "$w1\WEB-INF\lib" -Force | Out-Null
Copy-Item "$work\demo-core-1.0.0.jar" "$w1\WEB-INF\lib\" -Force
Copy-Item "$work\demo-utils-2.1.0.jar" "$w1\WEB-INF\lib\" -Force

# ---------- v2 webapp ----------
$w2 = "$work\webapp-v2"
WT "$w2\index.html" $htmlV2
WT "$w2\css\main.css" $cssV2
WT "$w2\js\app.js" $jsV2
WT "$w2\js\utils.js" $utilsV2
WT "$w2\WEB-INF\web.xml" $xmlV2
WT "$w2\WEB-INF\classes\app.properties" $propV2
WT "$w2\WEB-INF\classes\log4j.properties" $log4j
Copy-Item "$work\classes-v2\com" "$w2\WEB-INF\classes\com" -Recurse -Force
New-Item -ItemType Directory -Path "$w2\WEB-INF\lib" -Force | Out-Null
Copy-Item "$work\demo-core-1.2.0.jar" "$w2\WEB-INF\lib\" -Force
Copy-Item "$work\demo-utils-2.1.0.jar" "$w2\WEB-INF\lib\" -Force
Copy-Item "$work\commons-lite-1.5.jar" "$w2\WEB-INF\lib\" -Force

& $jarTool cfM "$out\demo-app-v1.war" -C $w1 .
& $jarTool cfM "$out\demo-app-v2.war" -C $w2 .

# ---------------- 多差异包（用于「超过最大补丁文件数量」的提示截图） ----------------
$b1 = "$work\bulk-v1"
$b2 = "$work\bulk-v2"
WT "$b1\index.html" $htmlV1
WT "$b2\index.html" $htmlV1
for ($i = 1; $i -le 25; $i++) {
    $n = ('{0:d2}' -f $i)
    WT "$b1\files\f$n.txt" ("id=$n`nname=item $n`nvalue=1`nstatus=closed`n")
    WT "$b2\files\f$n.txt" ("id=$n`nname=item $n`nvalue=2`nstatus=closed`n")
}
& $jarTool cfM "$out\demo-bulk-v1.war" -C $b1 .
& $jarTool cfM "$out\demo-bulk-v2.war" -C $b2 .

# ---------------- 超上限盘（320 个差异，用于「超过最大补丁文件数量 300」的提示截图） ----------------
$c1 = "$work\bulk320-v1"
$c2 = "$work\bulk320-v2"
WT "$c1\index.html" $htmlV1
WT "$c2\index.html" $htmlV1
for ($i = 1; $i -le 320; $i++) {
    $n = ('{0:d3}' -f $i)
    WT "$c1\files\f$n.txt" ("id=$n`nname=item $n`nvalue=1`nstatus=closed`n")
    WT "$c2\files\f$n.txt" ("id=$n`nname=item $n`nvalue=2`nstatus=closed`n")
}
& $jarTool cfM "$out\demo-bulk320-v1.war" -C $c1 .
& $jarTool cfM "$out\demo-bulk320-v2.war" -C $c2 .

Get-ChildItem $out | Select-Object Name, Length | Format-Table -AutoSize
