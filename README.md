# PixelTunes

Glassy, modern Android music player. Build happens on GitHub Actions (no local SDK needed).

## First push
```
git init -b main
git add -A
git commit -m "initial project"
git remote add origin https://github.com/<you>/PixelTunes.git
git push -u origin main
```
Then open the repo → Actions → "Build APK". On success download the `app-debug` artifact.
On failure open the run, the step "Show errors only" prints the errors: paste them to opencode.

## Not done yet
- Bundled pixel font (using Monospace), 8-bit click sounds, shuffle/queue screen, proper app name/icon polish.
