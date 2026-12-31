# Store assets

`compose.py` builds every Google Play graphic and the README images from real app screens.

```bash
python3 -m venv /tmp/nf-assets-venv && /tmp/nf-assets-venv/bin/pip install pillow
NETFLOW_SHOTS=/path/to/captures /tmp/nf-assets-venv/bin/python tools/store-assets/compose.py \
  icon feature phone tab7 tab10 readme screens check
```

- **Inputs**: raw `adb exec-out screencap -p` captures in `$NETFLOW_SHOTS/{phone,tab7,tab10}/<screen>.png`
  (`home`, `activity`, `connection`, `insights`, `apps`, `app-detail`, `dns`, `settings`). Phone
  captures are 1080×2400; tablet captures come from an emulator with `wm size 1200x1920 && wm density 240`
  (7-inch) or `wm size 1600x2560 && wm density 320` (10-inch). Use System UI demo mode for a clean status bar.
- **Brand**: colours are read from `ui/theme/Color.kt` and `res/values`, the icon from
  `res/drawable/ic_launcher_foreground.xml`. Text uses Roboto (set `NETFLOW_FONT` if it isn't found).
- **Rendering**: headless Google Chrome with a temporary profile, then Pillow for validation.
- **Outputs**: `fastlane/metadata/android/en-US/images/` (icon 512×512, feature graphic 1024×500,
  phone 1080×1920, 7-inch 1260×2240, 10-inch 1620×2880; all 9:16, RGB without alpha except the icon)
  and `docs/images/` (README hero and per-screen previews). `check` validates sizes and formats.

The VPN-declaration demo video (`docs/media/netflow-vpn-demo.mp4`) was recorded with
`adb shell screenrecord` and captioned with ffmpeg overlays.
