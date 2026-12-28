# README art sources

The images in `screenshot/readme/` are rendered from these pages (Google Sans from the app, the app's own screenshots).

Re-render one at 2x with headless Chrome or Chromium, from this folder:

```bash
chrome --headless=new --hide-scrollbars --allow-file-access-from-files \
  --default-background-color=00000000 --force-device-scale-factor=2 \
  --window-size=1280,640 --screenshot=../hero.png hero.html     # remote.html: 1280,720; together.html: 1280,640
```
