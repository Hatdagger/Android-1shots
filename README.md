# Android 1-shots

Small one-off Android apps and games. Each one lives in its own folder and is built into an APK by GitHub.

## App Hub

One app that lists all your apps and games (two tabs: *Games* and *Apps*) and installs the newest build of each straight from GitHub. Made for setting up a new device quickly.

- **New device:** install App Hub, open a tab and tap *Install / update all*. Android asks you to confirm each app in turn. Apps that need a newer Android or another processor are greyed out.
- **Each app:** shows what's installed and whether a newer build is out; *Install*, *Update* or *Open*. Tap a row for more: reinstall, the release page, uninstall.
- **The list** is `app-hub/app/src/main/assets/catalog.json`. App Hub reads it from GitHub every time it refreshes, so adding an app there shows up on every device without a new App Hub build. Each entry names the repo, the release tags to look in (`pocketbar-v*` style, or a fixed tag like `android-latest`) and the APK's file name; the newest matching file wins.
- **Light:** runs from Android 4.1 up (first-gen Nexus 7), no Google Play Services, no libraries. It asks GitHub once per repo and remembers the answers, so it stays well under GitHub's hourly limit and still shows the list offline.
- **Download:** grab the newest `AppHub` APK from the [Releases](../../releases) page. App Hub keeps itself up to date: it checks on every start (or tap *Check for updates*) and shows a banner when a newer App Hub is out.
- **Code:** `app-hub/app/src/main/java/com/apphub/app/` — `Catalog.java` finds the newest builds, `Installer.java` downloads and installs them, `MainActivity.java` is the screen.

Any push that changes `app-hub/` rebuilds the APK and publishes a new release.

## Force Uninstall

Removes, switches off and brings back any app, system apps included (Google Messages, Play services, Chrome, the maker's extras), with no computer, no Play Store and no Shizuku. It pairs with the tablet's own *Wireless debugging* the way a computer would, which gives it the same rights as `adb shell`.

- **Setup (once, needs Wi-Fi):** turn on Developer options (tap *Build number* 7 times), turn on *Wireless debugging*, tap *Start pairing* in the app, then *Pair device with pairing code* in Settings and type the 6-digit code into the app's notification. Split screen with the port and code typed in by hand also works.
- **After that:** the app turns Wireless debugging back on by itself when it needs it (it grants itself that right on the first connection). Wireless debugging only runs while on Wi-Fi.
- **Uninstall** system apps with `pm uninstall --user 0` (gone for you, restorable), apps you added are deleted completely. **Disable** uses `pm disable-user`. **Restore** uses `cmd package install-existing`. Tick several apps to do them in one go; filters for Google apps, system apps and removed ones.
- **Safety:** core parts of Android, your home screen and your keyboard get a loud warning (removing them can stop the tablet from starting). *History* lists everything done and has *Bring everything back*. A factory reset also brings every removed system app back.
- **Needs:** Android 11 or newer for pairing.
- **Download:** grab the newest `ForceUninstall` APK from the [Releases](../../releases) page, or install it from App Hub.
- **Code:** `force-uninstall/app/src/main/java/com/forceuninstall/app/` — `Adb.java` connects and runs commands, `PairingService.java` does the notification pairing, `MainActivity.java` is the screen. The ADB client itself is bundled source from libadb-android (see `force-uninstall/third_party/`).

Any push that changes `force-uninstall/` rebuilds the APK and publishes a new release.

## RockSync

Manages music and video on a Rockbox player (iPod, Sansa, iriver, FiiO and others) from your phone, and grabs songs and videos from YouTube for it.

- **YouTube tab:** YouTube's own site inside the app. On any video or playlist a sheet offers **Music** (MP3, M4A or Opus, with tags and cover art) or **Video** (converted to Rockbox's `.mpg` video format, sized for the player's screen). Sharing a YouTube link to RockSync from another app works too. **Playlists:** on a playlist page, or while watching a video that's part of one (pick *Whole playlist*), the whole list is queued; each song becomes its own queue item, and on the player the playlist gets its own folder (`Music/<Playlist>/01 - Song.mp3`, …) plus a `<Playlist>.m3u8` Rockbox playlist in track order. YouTube Mixes stop at 50 songs.
- **Queue:** everything waiting for the next sync, with download and conversion progress. *From phone* adds songs and videos already on the phone. Removals marked on the Player tab wait here too.
- **Sync:** a cartoon hatchback cruises down a coastal highway while the app looks for the player (it speeds up while syncing). Plug it in with a USB OTG cable (Rockbox switches to USB disk mode), tap *Allow access* once per player, then *Sync*. Music goes in `Music/<Artist>/`, video in `Videos/` (both changeable in Settings). Files already on the player are skipped.
- **Player:** browse what's on the player, see free space, remove files (now or at the next sync), or copy them back to the phone.
- **Downloader:** yt-dlp and FFmpeg come bundled (youtubedl-android); yt-dlp updates itself from GitHub twice a day, since YouTube changes often. Settings has *Update now*.
- **Needs:** Android 7 or newer, and a phone that supports USB drives over OTG (most do). Players formatted for Mac (HFS+) can't be read by Android; FAT32 works.
- **Install Rockbox on an iPod** (Rockbox tab › *Install Rockbox on an iPod*): turns a stock iPod (1G–5.5G Video, Mini, Photo/Color, Nano 1G) into a Rockbox player straight from the phone, over a USB OTG cable, no root. It's a Java port of Rockbox's `ipodpatcher`: it reads the iPod over USB, converts a Mac-formatted iPod to FAT32 if needed (erases it, after typing ERASE), saves a backup of Apple's firmware on the phone, adds the official Rockbox bootloader, then after a replug copies the official Rockbox release and fonts onto the iPod. Hold on while booting starts Apple's firmware. Remove bootloader and restore backup are there too. Not for iPod Classic or Nano 2G and later.
- **Rockbox tab:** browse the themes on themes.rockbox.org that fit your player, with previews, search and a *Looks like a stock iPod* filter, and install one in a tap. RockSync copies the theme's files, fetches any Rockbox fonts it needs, and switches it on (it writes the new look to `.rockbox/config.cfg.new`, which Rockbox picks up at its next start; other settings stay as they are). *Install Rockbox on an iPod* lives here too.
- **Download:** grab `RockSync-arm64.apk` (most phones) or `RockSync-arm32.apk` (older phones) from the [Releases](../../releases) page, or install it from App Hub. RockSync keeps itself up to date: it checks GitHub when it opens and shows an *Update* button on the Sync screen (Settings › *Check for updates now* checks straight away).
- **Code:** `rock-sync/app/src/main/java/com/rocksync/app/`. `Downloader.java` runs yt-dlp and the Rockbox video conversion, `Device.java` finds the player and reads its `.rockbox/rockbox-info.txt` for the model and screen size, `WorkService.java` runs downloads and the sync in the background, `DriveView.java` is the cartoon coastal drive animation, `RockboxTab.java`, `ThemeInstaller.java` and `ThemeLogic.java` are the theme browser and installer, `MainActivity.java` is the other screens.

Any push that changes `rock-sync/` rebuilds the APKs and publishes a new release.

## LRC Maker

Makes timed lyrics (`.lrc` files) for the music on your phone or tablet and saves each one next to its song, where music players, Rockbox included, look for it.

- **Automatic:** *Make lyrics for N songs* does every song in the list that has none; search first to do just one artist or folder. It looks the song up on [LRCLIB](https://lrclib.net) (free, no account). If only untimed words are found, the phone listens to the song and times them. If nothing is found, it writes the words by ear as well, and marks the song *Check words*, because some will be wrong.
- **Listening** runs on the phone with [whisper.cpp](https://github.com/ggml-org/whisper.cpp). It needs a one-time download: *Accurate* (190 MB) or *Quick* (60 MB). Your music isn't sent anywhere.
- **Japanese songs** come out as romaji, with an English translation under each line at the same time stamp (*Settings*; the Japanese writing can stay too). Romaji is made with [Kuromoji](https://github.com/atilika/kuromoji), English by Google Translate (ML Kit), both on the phone; the translator downloads about 50 MB once. *More* does the same for lyrics you already have.
- **By hand:** open a song to play it with its lyrics. *Edit words* to paste or fix them, *Tap times* to tap as each line starts (*Slower* plays at 70%), long-press a line to nudge, reword, add or delete it. *More* searches online by name or moves all times at once.
- **Needs:** Android 7 or newer. Listening is much faster on phones from about 2018 on.
- **Download:** the newest `LrcMaker` APK from the [Releases](../../releases) page, or App Hub. The app checks for its own updates.
- **Code:** `lrc-maker/app/src/main/java/com/lrcmaker/app/`. `Maker.java` is the online-then-listen order, `Online.java` the lookup, `Decoder.java` turns a song into sound samples, `Ears.java` and `cpp/ears.cpp` run whisper.cpp, `Aligner.java` matches known words to heard ones and builds lines, `Lrc.java` reads and writes the format, `Japanese.java` writes romaji, `Translate.java` the English, `SongActivity.java` is the player and editor.

Any push that changes `lrc-maker/` rebuilds the APK and publishes a new release.

## Gate Runner

An endless crowd-runner: steer your squad through math gates (+, ×, −, ÷), outnumber the red squads, and dodge the giant popstar's boots.

- **Download:** grab the newest APK from the [Releases](../../releases) page.
- **Game code:** `gate-runner/app/src/main/assets/index.html` (the whole game is that one page).
- **Android shell:** `gate-runner/app/src/main/java/com/gaterunner/app/MainActivity.java`.

Any push that changes `gate-runner/` rebuilds the APK and publishes a new release.

## Picross

A picture-logic puzzle (nonogram) made for touch, built for the first-gen Nexus 7 (Android 4.1.2). Fill in the squares so every row and column matches its numbers.

- **Playing:** tap a square to fill it, or drag to paint a line (the drag sticks to one row or column). The big button at the bottom switches between *Fill* and *Mark X*. Starting a drag on a square that is already marked clears that kind of mark.
- **Puzzles:** 5×5, 10×10 or 15×15, made fresh each time. Every one can be solved by logic alone, without guessing.
- **Help:** clue numbers turn grey when their row or column is right. *Check* flashes wrong squares in red. *Undo* steps back.
- **Saving:** the puzzle in progress and the timer are kept when you leave the app.
- **Light:** no internet permission, works offline, runs from Android 4.1 up.
- **Download:** grab the newest `Picross` APK from the [Releases](../../releases) page.
- **Game code:** `picross/app/src/main/assets/index.html` (the whole game is that one page).
- **Android shell:** `picross/app/src/main/java/com/picross/app/MainActivity.java`.

Any push that changes `picross/` rebuilds the APK and publishes a new release.

## Punch Line

A tap-to-punch clicker: an endless line of people (plus horses, feet, piñatas and stacks of dishes) slides in at the theme park, grocery store, DMV, library, cemetery, restaurant, coffee shop and trick-or-treat street. Four hits and they're down. No way to lose.

- **Download:** grab the newest `Punch Line` APK from the [Releases](../../releases) page.
- **Game code:** `punch-line/app/src/main/assets/index.html` (the whole game is that one page).
- **Android shell:** `punch-line/app/src/main/java/com/punchline/app/MainActivity.java`.

Any push that changes `punch-line/` rebuilds the APK and publishes a new release.

## SwipeKey

A system keyboard for every app, wearing the AIM for Android phone skins: Brick, Ice, Night Glow, the flip phones (they flip open when the keyboard appears), Wide Flip, Console TV, Pocket Mail, Music Player, Pocket Brick, Swivel, Pop-Tilt, Compact, Taco, Lipstick, Two-Way Pager, Clear Cordless, Calculator Watch, Rotator, Jelly Slider, Egg Pet, Wide T9 (the 8×2 keypad) and a plain SwipeKey skin.

- **Typing:** swipe or tap on QWERTY with word suggestions, or a phone keypad with T9 word guessing or multi-tap. Phones switch between keypad and QWERTY with the T9 / ABC button in the strip; the other gadgets use their own keys, like in AIM.
- **Light:** no Google Play Services, no internet permission, about 0.4 MB of words. Made for small Android 9 phones with 2 GB RAM, works from Android 4.4 up.
- **Setup:** install the APK, open SwipeKey, tap *Turn on SwipeKey*, then *Switch to SwipeKey*. Tap ◐ on the keyboard to change skins.
- **Download:** grab the newest `SwipeKey` APK from the [Releases](../../releases) page.
- **Code:** `swipekey/app/src/main/java/com/swipekey/app/` — `KeyboardView.java` draws the skins, `SwipeKeyService.java` does the typing, `SwipeDecoder.java` reads swipes.
- **Word list:** SCOWL words ranked with wordfreq data (CC BY-SA 4.0); see `swipekey/app/src/main/assets/words_LICENSE.txt`.

Any push that changes `swipekey/` rebuilds the APK and publishes a new release.

## PocketBar

A PSP-style home screen for the Retroid Pocket 5: a cross media bar with Settings, Photos, Music, Videos, Games and Internet over a drifting wave, with the clock and battery percentage at the top right. It's still a normal Android device underneath.

- **Games:** starts empty; *Add a game* lists your installed apps and emulators to pick from. Triangle (Y) on a game moves or removes it. *All apps* opens everything else.
- **Music:** built-in player. Browse folders on internal storage or the SD card, play or shuffle a folder, and it keeps playing in the background with the usual media notification. Select pauses, L2/R2 skip. *Settings → Music while gaming* chooses whether it pauses or keeps playing quietly when a game makes sound.
- **Playlists (from Local Hero):** *Music → Playlists*. Make your own playlists: Triangle (Y) on any song or folder → *Add to playlist*; inside a playlist, Y moves songs up/down or takes them out. Below them are mixes made for you: a time-of-day mix, *On repeat*, *Forgotten favourites*, *Fresh finds*, and six mood mixes (Energetic, Upbeat, Chill, Melancholy, Intense, Focus). PocketBar learns from what you finish and what you skip, and *Mood sorting* listens to each song once in the background to work out its mood (A on it pauses it). Y on a mix saves it as a playlist; Y on a song (or on *Now playing*) has *Songs like this*.
- **Photos / Videos:** browse folders and view or play files. Left/right flips photos. Triangle (Y) on a photo, song or video can delete it; on a photo it can also set it as wallpaper.
- **Internet:** a simple browser with bookmarks. The left stick moves a mouse pointer, the D-pad jumps it to the nearest link in that direction, A clicks, the right stick scrolls, Select bookmarks a page, Start reloads. Triangle (Y) brings up the PSP menu: the title and address bar at the top and a row of icons at the bottom (tab list, back, forward, reload, home, bookmarks, history, search, text size, tools, help). D-pad picks, A chooses, up jumps to the address bar. Three tabs (red, yellow, blue): hold X (square) and press L1/R1 to switch; the current tab stretches out with its color. A built-in ad blocker (on by default, *Settings → Browser ad blocker*) blocks common ad and tracker sites. *Private browsing* (in Internet, or Triangle on *Web browser* or a bookmark) keeps nothing: no history, cookies, logins or cache, and it's wiped when you close it.
- **Media controls:** hold Select on the home screen to pop up small media controls (previous, play/pause, next, shuffle, repeat): D-pad and A pick a button, L1/R1 change song, Square shuffles, Triangle cycles repeat all / one / off, B closes. A quick tap of Select still plays or pauses.
- **Settings:** Wi-Fi on/off, pick a network and type its password, Bluetooth on/off and paired devices, brightness, volume, battery, storage, wallpaper from your gallery, theme color, update check, and shortcuts into Android's own settings pages.
- **PSP keyboard** for typing in PocketBar, in the PSP's light-blue look (keypad on the left, text and letter choices on the right): D-pad picks a key, A presses (again for the next letter), R1 locks the letter in or moves right, L1 moves left, X deletes, Y is space, Start is Enter, B cancels, Select switches abc / ABC / 123, and holding Select turns T9 word guessing on or off.
- **PSP keyboard everywhere:** the same keyboard works as a normal Android keyboard in every app. *Settings → PSP keyboard for all apps* turns it on (press A once to open Android's keyboard list and switch on "PocketBar PSP Keyboard", then A again to switch to it).
- **Sharing files between PocketBars:** in the File Manager's drive list, press A on *Share this device* to start sharing (it shows a 4-digit code). On the other PocketBar, open *FTP servers*: the sharing device is listed by name. Press A, type the code once, and browse, copy, move, rename and delete its files like a local folder. Sharing keeps running in the background until you turn it off; Start on *Share this device* makes a new code or changes the name. A PC FTP app also works: port 2121, user `pocketbar`, the code as password.
- **Portrait home screen:** held upright, PocketBar looks like a normal Android home screen. The clock, the music controls, app shortcuts, folders and Android widgets are all pieces you arrange yourself: long-press a piece and drag it anywhere; let go without dragging and it gets handles on its edges and corners to resize it freely, plus *Remove* (and *More* or widget *Settings*). Drop an app on a folder to put it inside. Long-press empty space to add an app, a widget or a folder, or to bring back the clock or music controls.
- **Updates:** *Settings → Check for updates* downloads the newest PocketBar release and installs it over the old one.
- **Display & lock screen** (in Settings): choose when the screen dims and when it turns off while PocketBar is open, separately for normal use, while music plays, and while charging with music playing. The PSP lock screen shows the clock and battery when the device wakes; press the same face button 4 times or peel the corner to unlock (needs Android's screen lock set to Swipe or None). With music on, Select pauses it and locks the music controls; press Select 4 times to resume. L1/R1/L2/R2 skip songs only while music plays, and never wake the device (a shoulder or trigger press turns the screen straight back off when PocketBar may turn the screen off). *Let PocketBar turn the screen off* allows sleep times shorter than Android's own, and lets L2 + R2 + Select + Start held together lock the device from any PocketBar screen. (On the home screen, L2, R2 and Start now act when let go, so they don't fire while you press the combo.)
- **Setup:** install the APK, open PocketBar, then *Settings → Set PocketBar as home screen*.
- **Older devices (Android 4.1 – 4.4, e.g. a first-gen Nexus 7):** the same APK runs there too. The Internet tab and *Running apps* are left out (they need Android 5.0+), the system bars are dimmed instead of hidden, and the wave starts in *Lite* mode (*Settings → Display → Wallpaper & theme → Wave* cycles On / Lite / Off). If *Check for updates* can't reach GitHub on an old device, install the new APK over USB instead.
- **Code:** `pocketbar/app/src/main/java/com/pocketbar/launcher/` — `XmbView.java` draws the bar, `HomeGrid.java` is the portrait home screen (`Widgets.java` handles Android widgets), `MainActivity.java` fills the categories, `MusicService.java` plays music, `OskView.java` is the keyboard, `Updater.java` checks the releases.

Any push that changes `pocketbar/` rebuilds the APK and publishes a new release.

## G9 Control

Remaps the back buttons and sets the lighting on the Lenovo Legion G9 controller (and the G9 2026). Works offline, so no Lenovo or GameSir account is needed.

- **Back buttons:** set L4, R4, L5 and R5 to A/B/X/Y, the D-pad, the bumpers and triggers, stick clicks, Select/Start or a stick direction. *Default* puts a button back how it came.
- **Turn a back button off:** choose *Nothing (off)* and tap *Set*.
- **Media controls:** hold a back button to turn other buttons into music and volume controls in any app. Hold the music button (L4) for L1 = previous song and R1 = next song. Hold the volume button (L5) for D-pad up/down = volume, A = play/pause and Start = mute. Turn on "G9 Media Controls" in Android's Accessibility settings, then tap *Learn* and press each back button. (On Android 13 and later, a downloaded APK may first need *App info → ⋮ → Allow restricted settings*.)
- **Lights:** both stick rings or one at a time. Pick Solid, Breathing, Rainbow or Off, then set the colour, brightness and speed. You can also give the Home button the same colour.
- **How it works:** it sends the same USB commands as Lenovo's app (GameSir's "GCM" commands, read out of the official APK). The changes are saved on the controller itself.
- **Setup:** put the G9 in Android mode (dark blue light; hold M + Home for 2 seconds to switch modes). In Xbox mode it shows up as a plain Xbox 360 controller and can't be configured. Then attach the tablet to the G9, open G9 Control and allow USB access. The log at the bottom shows every command and reply.
- **Download:** grab the newest `G9Control` APK from the [Releases](../../releases) page.
- **Code:** `g9-control/app/src/main/java/com/g9control/app/`. `G9Protocol.java` holds the commands and `G9Usb.java` handles the USB link.

Any push that changes `g9-control/` rebuilds the APK and publishes a new release.

## Duo Home

A home screen with only three big buttons: AIM, a built-in photo browser, and the camera. The clock, date and battery sit at the top.

- **AIM:** opens AIM for Android (or AIM Lite if that's the one installed) and shows its icon on the button.
- **Photos:** every photo on the device in a grid, newest first. Tap the title to pick an album. Tap a photo to see it full screen: swipe for the next one, pinch or double-tap to zoom, tap to hide the buttons. *Delete* (bottom right) removes the photo from the device after asking first.
- **Camera:** opens the device's own camera app. Pictures taken there show up in Photos.
- **Hidden menu:** press and hold the clock for Android settings, changing the home screen app, and *Check for updates*.
- **Light:** no Google Play Services, works from Android 5 up, made with the small Android 9 phones in mind.
- **Setup:** install the APK, open Duo Home, tap *Tap here to make this the home screen* and choose Duo Home.
- **Download:** grab the newest `DuoHome` APK from the [Releases](../../releases) page.
- **Code:** `duo-home/app/src/main/java/com/duohome/app/`. `HomeActivity.java` is the home screen, `GalleryActivity.java` the photo grid, `ViewerActivity.java` and `ZoomImageView.java` the full-screen viewer, `Updater.java` checks the releases.

Any push that changes `duo-home/` rebuilds the APK and publishes a new release.

## Snap Gallery

A quick, simple gallery for photos and videos, made for the Lenovo Tab One (Android 14). No Google Play Services, no internet permission.

- **Albums:** the first screen shows every folder (Camera, Screenshots, Downloads…) as a tile with its newest picture, plus *All* at the start.
- **Grid:** tap an album for its photos and videos, newest first. Videos show their length. Drag the scroll handle on the right to jump through big albums.
- **Viewer:** tap a picture to see it full screen. Swipe for the next one, pinch or double-tap to zoom, tap to hide the buttons. Videos have a big ▶ button and play right in the app. *Share* sends it to another app.
- **Deleting photos:** press and hold a picture to start selecting (or tap *Select*), tap more, then *Delete*. *All* selects everything in that album. *Delete* in the viewer removes just that one.
- **Deleting albums:** press and hold an album on the first screen, tap any others, then *Delete*. Everything inside goes to Trash.
- **Trash:** deleted things go to Android's own Trash for 30 days. *Trash* (top right) shows them with the days left; select and *Restore* or *Delete* for good, or *Empty Trash*.
- **Quick delete (optional):** Android shows its own "Allow?" box on every delete. *⋮ → Quick delete* opens the *Media management* switch; with it on, Snap Gallery asks once itself and Android stays quiet.
- **Setup:** install the APK, open Snap Gallery and allow photos and videos. If you picked *Select photos* instead of *Allow all*, a blue bar at the top lets you allow all.
- **Download:** grab the newest `SnapGallery` APK from the [Releases](../../releases) page. Needs Android 11 or newer.
- **Code:** `snap-gallery/app/src/main/java/com/snapgallery/app/` — `AlbumsActivity.java` is the album screen, `GridActivity.java` the photo grid (also Trash), `ViewerActivity.java` and `ZoomImageView.java` the full-screen viewer, `VideoActivity.java` plays videos, `Thumbs.java` loads the thumbnails, `Ui.java` does the delete / trash requests.

Any push that changes `snap-gallery/` rebuilds the APK and publishes a new release.

## LongBox

A comic and manga reader for CBZ, CBR (including RAR5) and CB7 files, plus a maker that turns a set of pictures into a comic.

- **Reading modes:** *Left → right* pages for comics, *Right ← left* pages for manga, or *Long strip* for webtoons (pages stacked and scrolled). LongBox guesses: the comic's own ComicInfo.xml first, then whatever you last chose in that folder, then very tall pages mean long strip. Tap the middle of the screen to change it; your choice is kept for that comic and its folder.
- **Pages:** swipe or tap the sides to turn (manga turns the other way), pinch or double-tap to zoom, *Fit: screen / width*.
- **Long strip:** scroll like a web page, tap the top or bottom quarter to jump a screen, pinch to zoom. Very tall strips are cut into slices so they stay sharp.
- **Next comic:** finishing a comic opens the next one in the same folder (in name order). In page mode swipe past the end card; in long strip keep pulling up past the end.
- **Keys:** volume buttons, D-pad and controller L1/R1 turn pages; Y or Start shows the menu.
- **Library:** *Recent* (with covers and where you got to) and *Folders* (browse internal storage and SD cards). Long-press a comic to restart it or find its folder.
- **Make a comic:** pick pictures or a whole folder, reorder them, choose the reading direction (saved inside the file as ComicInfo.xml) and save as CBZ or CBR. A CBR made here is ZIP inside, because only WinRAR can make real RAR files; readers open it fine.
- **Access:** asks for *All files access* so it can see whole folders and move on to the next comic.
- **Download:** grab the newest `LongBox` APK from the [Releases](../../releases) page.
- **Code:** `longbox/app/src/main/java/com/longbox/app/` — `PageView.java` (paged), `StripView.java` (long strip), `Book.java` (opening archives), `MakerActivity.java`.
- **Uses:** 7-Zip-JBinding-4Android (LGPL 2.1) to read RAR and 7z files.

Any push that changes `longbox/` rebuilds the APK and publishes a new release.

## Retro Finder

GameStop's retro section, made easy to shop. The app opens gamestop.com with the Retro Finder on top (the red *🕹️ Retro Finder* button brings it back after you close it).

- **Stock:** show everything, or only games in stock online or at stores near you; hide what's out of stock everywhere.
- **Sorting and filters:** price, popularity, nearest store, most stores nearby, name, platform, rating, newest; search, platforms, condition and price range.
- **Stores near you:** enter your ZIP and a radius (15 to 200 miles). Each game shows how many stores have it and the closest one; tap it for every store with address, phone and directions. The *Stores nearby* tab lists every store in range, closest first; tap one to see just that store's games.
- **Back button:** closes the store sheet, then the finder, then goes back on the site. *Open on GameStop* shows the product page over the finder, so your list stays put.
- **Needs:** Android 7 or newer with an up-to-date *Android System WebView* (or Chrome).
- **Download:** grab the newest `RetroFinder` APK from the [Releases](../../releases) page, or install it from App Hub.
- **Code:** `retro-finder/app/src/main/assets/app.js` is the finder itself (plain JavaScript, also usable as a browser userscript: `retro-finder/userscript/build.sh`), `MainActivity.java` is the app around it. `retro-finder/userscript/HANDOVER.md` explains how it reads GameStop's stock.

Any push that changes `retro-finder/` rebuilds the APK and publishes a new release.
