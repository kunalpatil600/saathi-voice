---
name: settings
display: Settings
hindi: सेटिंग्स
packages: ["com.android.settings"]
aliases: ["Settings", "सेटिंग", "सेटिंग्स"]
description: Wi-Fi, Bluetooth, brightness, sound, apps
deep_links: ["android.settings.SETTINGS", "android.settings.WIFI_SETTINGS", "android.settings.DISPLAY_SETTINGS", "android.settings.ACCESSIBILITY_SETTINGS"]
---
## What it is
The phone's system settings. Names and order of items differ by brand and Android version.

## Screens
- **Main list:** a search box at the top, then categories: Network & internet / Connections, Connected devices, Apps, Notifications, Battery, Display, Sound, Accessibility, Security, About phone…
- **Inside a category:** more rows; many rows have a switch on the right.

## Features
- **Find any setting:** the search box at the top, by name.
- **Brightness:** Display → Brightness level (a slider). Also in the quick-settings panel.
- **Wi-Fi / Bluetooth / mobile data / flashlight:** quick switches in the panel pulled down from the top of the screen.
- **Volume:** Sound → volume sliders, or the phone's volume keys.
- **Font size:** Display → Font size (useful for older users).

## Known behaviour
- Tapping a switch changes it immediately; to only check its state, read whether it is on or off.
- For an app installed outside the Play Store, Android 13+ blocks turning on its accessibility service until "Allow restricted settings" is chosen in that app's App info ⋮ menu.
