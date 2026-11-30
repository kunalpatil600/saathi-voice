---
name: chrome
display: Chrome
hindi: क्रोम
packages: ["com.android.chrome"]
aliases: ["Chrome", "Google Chrome", "क्रोम", "Internet"]
description: Web browser and Google search
---
## What it is
Google's web browser.

## Screens
- **New tab:** the Google logo, a search box "Search or type URL" (also "Search Google or type URL"), shortcuts to frequent sites, and sometimes news cards.
- **Web page:** the address bar at the top, a tab-count square and ⋮ menu at its right.

## Features
- **Search:** tap the address bar, type, press Enter on the keyboard.
- **Open a site:** use open_url with the address (no typing needed). Typing it in the address bar also works.
- **Read a page** (a job, an article, results): read_page returns the whole page's text in one go; no need to scroll to read.
- **Find a section on a site** (Careers, Jobs, Internships, Contact): look for it in the page's menu (☰ at the top) or at the very bottom of the page (the footer has most links); if the site has a search or filter box, use it. If you know the exact address (e.g. a site's /careers page), open_url it directly. Not found that way: the sitemap (site.com/sitemap.xml, or the address named in site.com/robots.txt) lists every page; read_page it and open_url the right one. Last resort: google.com/search?q=site name + page.
- **Back:** the phone's back button goes to the previous page.

## Known behaviour
- First launch may ask to sign in or to choose a search engine; "No thanks" / "Use without an account" skips it.
- Sites often show cookie or notification pop-ups that cover the page: "Accept", "OK", "Got it" or "×" closes them.
- Job sites often list openings through a filter (Type: Internship) or a search box; the first job is the first row of the list under the filters.
- A page that is still loading shows few elements: wait by reading the screen again before giving up.
