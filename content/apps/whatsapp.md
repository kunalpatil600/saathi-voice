---
name: whatsapp
display: WhatsApp
hindi: व्हाट्सऐप
packages: ["com.whatsapp", "com.whatsapp.w4b"]
aliases: ["WhatsApp", "Whats App", "व्हाट्सऐप", "व्हाट्सएप"]
description: Chats, voice/video calls, status, groups
deep_links: ["https://wa.me/<number with country code>?text=<urlencoded text> opens that chat with the text typed in"]
---
## What it is
Messaging app. `com.whatsapp.w4b` is WhatsApp Business (same layout).

## Screens
- **Home:** bottom tabs Chats, Updates (status), Communities, Calls. Top: camera icon, ⋮ menu. A search bar sits above the chat list (may say "Ask Meta AI or Search"). Green round button bottom-right starts a new chat.
- **Chat:** top bar has back arrow, contact name (tap for profile), video-call and voice-call icons, ⋮. Bottom: text field "Message", emoji, attach (paperclip), camera. The round button on the right is a **mic** while the field is empty and becomes **Send** (paper plane) once text is typed.
- **Search results:** grouped into chats, contacts and messages.

## Features
- **Send text:** in a chat, type in "Message", then the Send button.
- **Voice note:** hold the mic button; releasing sends it. A plain tap on the mic only shows a hint.
- **Call:** voice-call or video-call icon in the chat top bar.
- **Message ticks:** one grey = sent, two grey = delivered, two blue = read.

## Known behaviour
- UI language follows the phone: labels may be Hindi.
- A chat with an unknown number shows Add / Block / Report buttons at the top.
- Pop-ups: chat backup reminder, Meta AI intro, "allow contacts". Each has a close or "Not now" option.
- In a group, a long press on a message opens actions (reply, forward, delete) in the top bar.
