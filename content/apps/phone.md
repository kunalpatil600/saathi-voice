---
name: phone
display: Phone
hindi: फ़ोन
packages: ["com.google.android.dialer", "com.samsung.android.dialer", "com.android.dialer"]
aliases: ["Phone", "Dialer", "फ़ोन", "डायलर"]
description: Calling, recent calls, keypad
deep_links: ["tel:<number> with ACTION_DIAL opens the keypad with the number filled in, without calling"]
---
## What it is
The phone's calling app. Google's Phone app on most phones; Samsung and Xiaomi have their own with a similar layout.

## Screens
- **Google Phone:** bottom tabs Favourites (Home), Recents, Contacts; a round keypad button bottom-right.
- **Keypad:** number field at the top, digits, and a green call button at the bottom.
- **In a call:** contact name and timer; buttons Mute, Keypad, Speaker, Add call, Hold; a red button ends the call.
- **Incoming call:** answer (green) and decline (red), by tap or swipe depending on the phone.

## Features
- **Call a number:** open the keypad with the number, then the green call button.
- **Call back:** in Recents, the phone icon next to an entry calls that number.
- **Speaker:** the Speaker button during a call.

## Known behaviour
- Dual-SIM phones may ask "Choose SIM for this call" (SIM 1 / SIM 2) after the call button.
- The first launch may ask to become the default phone app or for permissions.
