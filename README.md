# Ignition Vision Scaling Fix

[![Build](https://github.com/bearinmindcat/ignition-vision-scaling-module/actions/workflows/build.yml/badge.svg)](https://github.com/bearinmindcat/ignition-vision-scaling-module/actions/workflows/build.yml)
[![Ignition](https://img.shields.io/badge/Ignition-8.1.35+-rebeccapurple.svg)](https://inductiveautomation.com/)
[![Vision](https://img.shields.io/badge/Vision-clients-orange.svg)](#requirements)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

Keeps numbers and labels readable when a Vision client window is smaller than its screens were designed for: half the screen (side by side or top and bottom), a quarter, a phone over Remote Desktop, or a PC at 125 % display scaling.

Without it, value boxes cut their numbers off: only a thin slice through the middle of the digits shows, so they read as dots and dashes, and labels end in "..." even when there is room. Below 800x600 the client also stops shrinking and adds scroll bars, docked title bars and menus keep their full size, and popups get cut off. With it, the same boxes show the whole number, a little smaller, and the whole client shrinks evenly, like a picture. At full size nothing changes, unless the project was built for a bigger screen than the client has (see **Screens bigger than the monitor**).

<p align="center">
  <img src="docs/toggle.gif" alt="One Vision client at half the screen, with the module's settings window above an enlarged dashboard card: with Turn on Vision Scaling Fix unticked, the Wet Well Level, Flow and Pump 1 Speed boxes show only slivers of their digits; ticked, the same boxes read 9.62, 4.318 and 61.5; then off and on once more" width="760">
  <br>
  <sub>The problem and the fix in one client at half the screen (960 x 1140): with the module turned off in its settings window (Ctrl+Period), Vision cuts the values off; turned on, the same boxes show the whole number. The card is enlarged. <a href="docs/toggle.mp4">Video</a> of the whole window (MP4, 0:17).</sub>
</p>

<p align="center">
  <img src="docs/demo.gif" alt="The same dashboard card in two Vision clients while their windows shrink from full screen to 560 x 360 px: with the module off, the Wet Well Level, Flow and Pump 1 Speed values lose their top and bottom until only dashes are left; with it on they stay whole" width="100%">
  <br>
  <sub>Two Vision clients on Ignition 8.1.35 showing the same demo window while both shrink from full screen to 560 x 360 px. Left: module turned off. Right: module on. The card is enlarged so you can see the pixels. The <a href="docs/demo.mp4">video</a> (MP4, 0:41) shows both whole windows shrinking side by side at full resolution.</sub>
</p>

Forum thread with the same problem: [Layout on numeric text field versus numeric label](https://forum.inductiveautomation.com/t/layout-on-numeric-text-field-versus-numeric-label/80923). The workarounds there (taller fields, or turning Scale Font off and adding a resize script to every field) mean editing every component; this module does it for every window, with nothing to change in the project.

## Before and after

The demo window (a made-up plant dashboard designed at 1920 x 1080, with value boxes 26 px tall) in two clients side by side. Click a picture for full size.

<img src="docs/half.png" alt="Half the screen: with the module off, the value boxes show only fragments of the digits and the screen scrolls sideways; with it on, every value is whole and the whole dashboard fits" width="100%">

<img src="docs/quarter.png" alt="A quarter of the screen: with the module off, the values are chopped and only part of the dashboard shows behind scroll bars; with it on, the whole dashboard fits with every value whole" width="100%">

<img src="docs/closeup.png" alt="The first card enlarged at half and at a quarter of the screen: off, the boxes show 9.62, 4.318 and 61.5 cut down to dashes; on, they read 9.62, 4.318 and 61.5" width="100%">

The demo's other two windows, with tables and the less common components:

<img src="docs/tables.png" alt="A quarter of the screen, Tables window: with the module off, the Power Table and Table keep full-size headers and rows, so only the first row or two show behind scroll bars; with it on, both tables shrink with the window and show all their rows" width="100%">

<img src="docs/parts.png" alt="A quarter of the screen, Parts window: with the module off, the meter is cut off at the edge with its numbers crowding the needle, the date box shows only a slice of its text, and the check boxes are below the visible area behind scroll bars; with it on, the realtime chart controls, tree, meter, slider, digital display, date and check boxes all fit and read whole" width="100%">

## Why Vision cuts things off

When the window is smaller than the design size, Vision's relative layout shrinks each box and the text inside it, but not the box's border. Ignition's look and feel gives a text field a fixed 8 px of border and padding in height (4 at the top, 4 at the bottom) at every size.

- **Full size:** a value box designed 34 px tall loses 8 px to the border. That doesn't matter: there's still room for the digits.
- **Half screen:** the same box comes out about 12 px tall. The border still takes 8 px, leaving 4 px for text that needs about 11. Only the middle slice of the digits shows.

Smaller causes:

- **"..." on labels and buttons:** Vision rounds the shrunk font to a whole point size (the smaller of the width and height ratios, rounded), sometimes up, so the text ends up a bit wider than its box.
- **Docked windows keep their size:** a title bar or menu docked at the edge stays its full pixel size, so the main screen is squeezed into whatever space is left.
- **Windows display scaling:** at 125 %, Java reports a 1920x1200 screen as 1536x960. To Vision the screen is 20 % smaller, so a window designed 1920 wide is shrunk to 80 % even when maximized, and more again at half screen.
- **Text bigger than its box over Remote Desktop:** Ignition's look and feel draws a component's text at its font size times the Windows DPI ÷ 96 whenever Java isn't scaling the screen itself. A client started in a Remote Desktop session at 100 % (a phone) on a server whose Windows reports 125 % draws every label 25 % bigger than Vision laid it out: names run past their boxes and buttons end in "...".

## What it does

Each fix has its own check box in the settings window (**Ctrl+Period** in a client), all on by default, under a master switch.

<img src="docs/settings.png" alt="The Vision Scaling Fix settings window: a Turn on Vision Scaling Fix switch; under Text, value boxes, labels, buttons, tables, charts and tabs, and read tiny text; under Small windows, title bar and menus, header bars and bottom tabs, popups, and a Smallest size choice set to Any size, and a Screen position choice set to Centered (Vision)" width="480">

**Text.** After Vision lays a window out, each component drawn below 97 % of its design height gets:

- **Value boxes:** a 1 px line border whose padding shrinks with the box, in place of the fixed 8 px, and text that fits. The padding goes first: a box whose digits the design lets fill it gives up its padding before its number is drawn smaller than Vision's own size. Spinners and the Popup Calendar's date box get the same, and so does a template instance framed by the look and feel's field border: its frame keeps its look, but its padding shrinks with the instance, so the template inside isn't squeezed into what 8 fixed pixels leave.
- **Check boxes and radio buttons:** the box (or circle) shrinks with the button instead of staying full size beside the shrunk text. Ignition's look and feel draws the box itself only while a button has no icon of its own, so the module gives the button an icon that draws the look and feel's box, in the button's state, at the smaller size.
- **Labels and buttons:** the exact (fractional) font size, shrunk in quarter-point steps until the text fits, instead of ending in "...". They shrink at most to 75 % of Vision's own size; text that still doesn't fit ends in "..." as in Vision, and shows whole on hover (with **Read tiny text** on). A button keeps its look-and-feel border, but the border's padding (6 px a side in Ignition's look and feel) shrinks with the button. HTML text is left alone (it wraps instead).
- **Tables, charts and tabs:** Vision's layout leaves these at full size; the module shrinks them with the component while the client is smaller than full screen: an alarm status table's rows, header and Acknowledge/Shelve buttons; a Table's or Power Table's row height and header font; an Easy Chart's title, axis and tick fonts (set on the live chart, so the pens an operator ticked stay ticked), its date range strip, which otherwise keeps its full height and squeezes the plot out of a small chart (the slider under the zoom bar stays while the plot still gets half the chart), and a realtime chart's controls (the "Last" spinner's frame and arrows, the units list and its arrow, the pause button); a tab strip's tab fonts, padding and spacing; a Comments Panel's (operator log's) Add Note bar and the spacing between notes; a Multi-State Button's buttons, whose fixed padding cut short labels ("XTRA..."); a Meter's numbers and value, whose fixed fonts ran into each other on a small dial. At any size, an alarm status table's columns keep the shares of its width they were saved with (Swing otherwise gives a narrow column's spare width away when the table shrinks, and the date in Active Time is cut to "12...."), and a side menu whose tabs don't fit their strip gets less padding between them instead of scroll arrows over the last ones: just as much less as Vision's own layout needs to show every tab, and the menu ends right under its last tab, as it was drawn at design size (tabs are whole pixels tall, so the padding alone left up to a pixel per tab as an empty band). Refitting a menu never changes the screen: the menu stays on the tab it shows and doesn't switch the main screen to it.
- **Read tiny text:** text that ends up smaller than 7 pt, or a label cut short with "...", shows at a readable size in a tooltip when the mouse is over it (a tap over Remote Desktop). A component's own tooltip is never replaced.

At any size, text is drawn at the size Vision laid it out: the module turns off the look and feel's extra text scaling by the Windows DPI (`Synthetica.font.respectSystemDPI`), which only applies while Java doesn't scale the screen itself, so the usual case is unchanged.

**Small windows.** While the client is smaller than its screen's full size, it shrinks as one picture:

- **Title bar and menus:** a window docked at an edge keeps its pixel size in Vision, so in a small window it takes most of the space. The module scales each docked window's thickness by how much smaller than full screen the client is. Vision's dock layout uses each docked window's current width or height.
- **Header bars and bottom tabs:** components anchored to an edge keep their pixel size in Vision and overlap the shrinking rest. The module lays them out as relative components (their layout flags) while the client is small.
- **Popups:** a popup bigger than the visible part of the window shrinks to fit it, centered, and gets its own size back when the window grows. Without this, Vision grows its desktop around the popup and adds scroll bars. A popup the operator has moved stays where they put it (only nudged back into view). The popup is fitted after the title bar and menus have their size, so it settles at once and stays put.
- **Screens bigger than the monitor:** a project built for 1920 x 1080 on a monitor with less room (1920 x 1200 at 125 % Windows scaling gives a full-screen client 1536 x 960) is drawn shrunk even at full screen, and the same problems show there: a title bar built 1920 wide runs off the right edge (its last buttons out of reach), anchored parts keep their full size and land on the graphics that shrink, and a side menu's last tabs are cut off. With this on (the default), a screen Vision draws smaller than its design size gets its anchored parts laid out as relative ones, a docked window shrinks by how much it is squeezed (a title bar to the client's width; a side menu that fits keeps its size), and a squeezed side menu's tabs shrink until they fit. A screen shrinks only as far as its content needs: one designed 1937 x 1210 with everything in its top left 1648 x 893 is drawn at full size where that fits, not at the 77 % its design size asks for. Other screens' tables and tabs keep Vision's look at full screen.
- **Smallest size:** Vision doesn't lay its screens out smaller than the project's Minimum Size (Project Properties → Vision → User Interface, 800x600 by default), and scrolls below that. **Any size** lowers that limit to 100x100, so the whole screen always stays in view. **Half the screen** keeps shrinking to half the screen and scrolls below that, so text stays readable. **The project's minimum** keeps Vision's own limit.
- **Screen position:** in a window of another shape than the screen (tall and narrow like a phone held upright, or short and wide like half a monitor), Vision fits the screen into the largest box with the screen's own proportions and centers it, with blank space on both sides. **Top left** puts the screen, and a menu docked beside it, at the top left, so all the free space is on one side. **Stretch to fill** stretches the screen to the whole window: shapes get taller or wider, text isn't stretched. Only the screen's own top-level parts move; panels inside keep their layout. **Centered** (Vision's own) is the default.

<img src="docs/position.png" alt="The demo dashboard in a tall, narrow window three times: Centered, a band in the middle with blank space above and below; Top left, the same band right under the menu bar with the blank space below; Stretch to fill, the cards stretched to the whole window" width="100%">

<img src="docs/position-wide.png" alt="The demo dashboard in a short, wide window three times: Centered, in the middle with blank space left and right; Top left, at the left with the blank space on the right; Stretch to fill, the cards stretched across the whole width" width="100%">

A maximized client is never changed by the small-window fixes (only by **Screens bigger than the monitor**, when it applies), and components back at (nearly) their design size get Vision's own border, font and layout back. Nothing is saved to the project, and uninstalling the module puts everything back in open clients right away.

Vision re-applies its own rounded font on every layout pass whenever the rounded size differs from the component's current one. So the module also writes its size into the component's layout font ratios: Vision's next pass arrives at the same size and leaves the font alone, instead of the two undoing each other. If something keeps changing a component back at the same size (more than 5 times a second), the module leaves it alone for 5 seconds, then tries again.

## What it doesn't fix

- **Proportions, by default:** with **Screen position** at Centered, Vision keeps a screen's proportions, so in a tall, narrow window it comes out small with blank space above and below. Top left moves that space to one side and Stretch fills it, but panels inside a screen keep their own proportions: they use the same layout flags for where a panel goes and how its contents are laid out, and in testing, changing them pulled the contents out of their panels.
- **Very small windows:** a 1920-wide screen in a quarter of a monitor has text 4 to 6 px tall, too small to read in any program. Use **Read tiny text**, or **Smallest size: Half the screen**.
- **Long labels:** a label whose text needs more than a 25 % smaller font to fit still ends in "..." (the whole text shows on hover).
- **Easy Chart controls:** in a short chart the date range shows only its zoom bar (arrows and zoom buttons still move the range); the long slider under it is hidden so the plot keeps its room.

Java can also zoom the whole client evenly, on a PC that always runs it small: `-Dsun.java2d.uiScale=0.5` makes Java report the screen twice as large, so Vision lays screens out at full size and Java draws them at half size. It works together with this module. In our tests (Vision Client Launcher 1.1.35) the launcher's JVM arguments reached only the launcher itself, not the client it starts; setting `JAVA_TOOL_OPTIONS=-Dsun.java2d.uiScale=0.5` before starting the launcher did reach the client.

## Requirements

- Ignition 8.1.35 or newer 8.1 (8.3 isn't supported yet)
- Vision clients (the Designer keeps Vision's own behavior while windows are edited; not Perspective)

## Installation

1. On the Gateway, go to **Config → Modules → Install or Upgrade a Module** and upload the `.modl`.
2. Restart the Vision clients (it was tested with newly started clients).

An unsigned build needs `wrapper.java.additional.N=-Dignition.allowunsignedmodules=true` (the next free `N`) in `ignition.conf` and a Gateway restart.

## Settings

**Ctrl+Period** in a Vision client opens the settings window, and so does `system.visionscaling.openSettings()` (for example from a client menu item). Changes apply at once and are saved for the current Windows user.

An administrator can set a fix for every user of one PC with a Java system property on the client, for example through `JAVA_TOOL_OPTIONS` before starting the Vision Client Launcher. A fix set this way is locked in the settings window.

| Property | What it does |
| --- | --- |
| `-Dvisionscaling.disabled=true` | turns the whole module off in that client (useful for comparing with and without it) |
| `-Dvisionscaling.enabled=false` | the master switch, "Turn on Vision Scaling Fix" |
| `-Dvisionscaling.fields=false` | value boxes |
| `-Dvisionscaling.labels=false` | labels |
| `-Dvisionscaling.buttons=false` | buttons |
| `-Dvisionscaling.parts=false` | tables, charts and tabs |
| `-Dvisionscaling.hover=false` | read tiny text |
| `-Dvisionscaling.docks=false` | title bar and menus |
| `-Dvisionscaling.anchored=false` | header bars and bottom tabs |
| `-Dvisionscaling.popups=false` | popups |
| `-Dvisionscaling.bigScreens=false` | screens bigger than the monitor |
| `-Dvisionscaling.minSize=half` | smallest size: half the screen (or a size such as `640x480`; `off` keeps the project's minimum) |
| `-Dvisionscaling.noScrollBars=false` | smallest size: the project's minimum |
| `-Dvisionscaling.position=top` | screen position: top left (`stretch` stretches to fill, `center` is Vision's own) |
| `-Dvisionscaling.debug=true` | writes a trace to `visionscaling-debug.txt` in the temp folder |

## Building

```
./gradlew build             # build/Vision-Scaling-Fix.unsigned.modl
```

Needs JDK 17 or newer (JDK 25 is too new for Gradle 8.10). After changing the version in `gradle.properties`, run `./gradlew clean build`.

To sign the module, set `ignition.signing.keystoreFile`, `keystorePassword`, `certFile`, `certAlias` and `certPassword` in `~/.gradle/gradle.properties`. The build then also writes `build/Vision-Scaling-Fix.modl`.

Releases: pushing a `vX.Y.Z` tag makes the Release workflow build the module, sign it with the repository's signing secrets (`SIGNING_KEYSTORE`, `SIGNING_CERT`, `SIGNING_KEYSTORE_PASSWORD`, `SIGNING_CERT_ALIAS`, `SIGNING_CERT_PASSWORD`) and attach both the signed and the unsigned module to a draft release. `scripts/upload-signed.sh vX.Y.Z` signs and attaches a release's module from a PC that has the keystore, for releases made before that.

## License

[MIT](LICENSE)
