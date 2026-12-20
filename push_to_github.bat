@echo off
chcp 65001 >nul
cd /d "%~dp0"

echo ============================================================
echo   Push YueShu Reader to GitHub  (private repository)
echo ============================================================
echo.
echo   Working directory: %CD%
echo.
echo   This script will:
echo     1. set remote 'origin' to  UbearILie/yueshu-reader
echo     2. push branch 'main'     (all local commits)
echo.
echo   The EMPTY private repository "yueshu-reader" is already
echo   created on github.com. You do NOT need to create anything.
echo.
echo   No token is stored in this script. During push, a Git login
echo   window may pop up - just sign in with your GitHub account
echo   (UbearILie) once. That is the only thing you need to do.
echo.
pause

echo.
echo --- current branch / commit count ---
git branch --show-current
git rev-list --count HEAD

echo.
echo --- set remote ---
git remote remove origin 2>nul
git remote add origin https://github.com/UbearILie/yueshu-reader.git
git remote -v

echo.
echo --- pushing to GitHub ---
git push -u origin main

echo.
if errorlevel 1 (
  echo [FAILED] Push failed. Open the guide MD file in the parent folder.
) else (
  echo [OK] Pushed. Verify at:
  echo      https://github.com/UbearILie/yueshu-reader
  echo      Make sure visibility is PRIVATE.
)
echo.
pause
