# RockboxPC
Rockbox 4.0 for the iPod Video as a Windows program. Put `RockboxPC.exe` on the iPod's drive, next to the
Music folder, and run it from there. It opens with the iPod's own skin, settings, playlists and database, and plays
the music on the iPod.

Nothing in the iPod's `.rockbox` folder is changed. What you change in the player is kept in
`%LOCALAPPDATA%\RockboxPC`, until the iPod has newer settings. Playlists saved outside `.rockbox`, and files deleted
in the player, do change on the iPod.

## Controls
| Keyboard | |
| --- | --- |
| Up / Down | scroll, or volume on the playing screen |
| Enter | select |
| Esc or Backspace | menu |
| Left / Right | back / forward, previous / next song |
| Space | play or pause |
| Right-click | iPod colors and themes, screen only, size, full screen, always on top |
| B, Shift+B | next, previous iPod color or theme |
| Tab | screen only, or with the iPod around it |
| F11 | full screen |
| 1, 2, 3 | window size |
| F1 | all keys |

In screen-only mode, drag the picture to move the window and its edges to resize it. The choices are remembered on the
PC, in `player.ini`.

**From the iPod:** plug it in while Rockbox is running (not Apple's disk mode). Its wheel and buttons then control the
player. For long presses, press Select+Right on the iPod until it says Presentation Mode, and keep the player's window
in front.

## Building
`skins.py` draws the iPod bodies; add a line to its list for another color.
`build.sh <work folder> <version>` downloads Rockbox 4.0 and SDL 2, applies `rockbox-4.0.patch`, adds `src/`, and
packs the PC builds of the codecs and plugins into the exe. GPL v2 or later, like Rockbox.
