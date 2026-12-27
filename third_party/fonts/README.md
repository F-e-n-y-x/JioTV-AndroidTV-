# Bundled fonts

`android/app/src/main/res/font/jtv_sans_*.ttf` are **Google Sans** (https://github.com/googlefonts/googlesans),
Copyright 2025 The Google Sans Project Authors, licensed under the SIL Open Font License 1.1
(`GoogleSans-OFL.txt`): static weights 400/500/600/700, subset to Latin, punctuation and the Hindi letters of
the Devanagari block, so English and Hindi use one family on every Android version. Any other script falls back
to the system font.

`build_google_sans.py` rebuilds the subsets with fontTools. They are modified versions and keep the original licence.

The app used Anek Latin / Anek Devanagari up to 2.0-beta.41 (`Anek*-OFL.txt`, `build_devanagari.py`); the README
images are still rendered with it.
