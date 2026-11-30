---
name: google-maps
display: Google Maps
hindi: गूगल मैप्स
packages: ["com.google.android.apps.maps"]
aliases: ["Maps", "Google Maps", "मैप", "नक्शा"]
description: Directions, navigation, places nearby
deep_links: ["google.navigation:q=<place> starts turn-by-turn navigation", "geo:0,0?q=<place> shows the place"]
---
## What it is
Google's maps and navigation app.

## Screens
- **Map:** search box "Search here" at the top, category chips below it (Restaurants, Petrol, ATMs…), a "my location" button at the right. Bottom tabs Explore, Go, Saved, Contribute, Updates.
- **Place card:** after a search, a card slides up from the bottom with name, rating, opening status and buttons Directions, Start, Call, Save, Share.
- **Directions:** "Your location" and the destination at the top; transport icons (car, bike, transit, walk); routes with time and distance. "Start" begins navigation.
- **Navigation:** next turn and distance at the top; time left and arrival time at the bottom; an × to exit.

## Features
- **Route to a place:** search the place, Directions, pick the transport icon, Start.
- **Nearby:** tap a category chip.

## Known behaviour
- If location is off, a dialog asks to turn it on ("OK" / "No thanks").
- Navigation speaks turn directions aloud, so Maya should stay quiet while it is active.
- A place card from last time may still be open on launch; dragging it down or back closes it.
