@echo off
chcp 65001 >nul
title 资产处置平台 - 后端
cd /d "%~dp0"

REM ============================================================
REM  后端一键启动（Windows 双击即可）
REM  1. 用本地 Maven 离线构建（依赖已在本地仓库）
REM  2. 启动 Spring Boot
REM  启动后前端经 vite proxy 访问本服务，接口文档见 /swagger-ui.html
REM ============================================================

set "MVN=C:\Users\yl\.m2\wrapper\dists\apache-maven-3.9.9-bin\4nf9hui3q3djbarqar9g711ggc\apache-maven-3.9.9\bin\mvn.cmd"
set "SETTINGS=G:\资产管理网\.mvn\settings.xml"
set "JAR=target\asset-platform-backend.jar"
REM 端口：8080 被本机 Steam（steamwebhelper）占用，默认跑 8081；
REM 必须与前端 frontend/.env.local 的 VITE_PROXY_TARGET 保持一致
if not defined PORT set "PORT=8081"

if not exist "%MVN%" (
  echo [提示] 未找到本地 Maven，尝试直接运行已构建的 jar...
  goto RUN
)

echo [1/2] 正在构建（离线模式）...
call "%MVN%" -s "%SETTINGS%" -o -B clean package -DskipTests -q
if errorlevel 1 (
  echo.
  echo [错误] 构建失败。可尝试：
  echo   powershell -ExecutionPolicy Bypass -File ..\scripts\mvn-autofix-build.ps1
  pause
  exit /b 1
)

:RUN
if not exist "%JAR%" (
  echo [错误] 未找到 %JAR%，请先构建
  pause
  exit /b 1
)

echo.
echo ============================================================
echo   资产处置平台 - 后端
echo   地址：http://localhost:%PORT%
echo   文档：http://localhost:%PORT%/swagger-ui.html
echo   停止：按 Ctrl + C
echo ============================================================
echo.

java -jar "%JAR%" --spring.profiles.active=dev --server.port=%PORT%
pause
