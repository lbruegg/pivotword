![Pivotword: speed reading for the text that is already on your Android screen](docs/images/banner.png)

# Pivotword

**Read articles, stories and reports one word at a time, right in the app where you found them.**
No copying, no sharing, no importing. Tap the floating bubble and start reading.

**[Download the APK](https://github.com/lbruegg/pivotword/releases/latest)** · Android 6 or newer · free and open source (GPLv3) · no internet permission

<p align="center">
  <img src="docs/images/demo.gif" width="560" alt="Tapping the bubble opens a window that shows the page word by word; pausing highlights the word in the text">
</p>

## Why it helps

When you read a page, your eyes keep jumping from word to word and line to line.
Pivotword takes the jumps away: every word appears in the same place, with one red letter that never moves.
This method is called RSVP, short for rapid serial visual presentation.

<p align="center">
  <img src="docs/images/screen-1.png" width="19%" alt="A page of text with the floating bubble at the right edge">
  <img src="docs/images/screen-2.png" width="19%" alt="The reading window showing a single word with one red letter">
  <img src="docs/images/screen-5.png" width="19%" alt="Reading is paused and the current word is highlighted in the text">
  <img src="docs/images/screen-4.png" width="19%" alt="The dimmed page with the hint: Tap the text where you want to start">
  <img src="docs/images/screen-3.png" width="19%" alt="The list in which you select the apps to read in">
</p>

## Features

- **Works where you read.** Use it in your browser, news app or e-book app, as long as the app shows real text.
- **Start anywhere.** Hold the bubble, then tap the text, and reading begins with that sentence.
  Handy for skipping to the comments or picking up a book in the middle of a page.
  While reading, ⌖ lets you tap a new spot, and ↶ takes you back if that was a mistake.
- **Never lose your place.** Pause, and the current word is highlighted in the text.
  Close the reading window, and the highlight stays for a few seconds so you can read on normally.
- **Keeps going by itself.** It scrolls down and reads on until the end of the page or chapter.
- **Natural rhythm.** Commas, full stops and paragraphs get a longer pause.
- **Your speed.** Choose from 100 to 1000 words per minute while you read.
- **Easy to catch up.** Jump back a sentence, or tap the word to pause.
- **English and German.** The app follows the language of your device.
- **Out of the way.** Move the bubble and the reading window wherever you like.
- **Private.** Your text stays on your device. No internet permission, no ads, no tracking, no account.
  [Check it yourself](#privacy).

## Install

1. Download the APK from [Releases](https://github.com/lbruegg/pivotword/releases/latest) and open it on your device.
2. Open Pivotword and select the apps you want to read in.
3. Tap "Open accessibility settings" and turn on "Pivotword". If Android reports a
   restricted setting, open the app info of Pivotword, tap the three-dot menu and allow restricted settings.
4. Open something to read and tap the bubble, or hold it to choose where to start.

Reading starts at the topmost visible paragraph. To start somewhere else, hold the bubble,
then tap the text at that spot, or swipe to cancel. In the reading window, ⌖ does the same.
When it says "End", go to the next chapter or page and press play.

## Privacy

The app uses an Android accessibility service, because that is how one app can read text shown by another.
That is a powerful permission, so here is what this one does with it:

- It only reads in the apps you select. None are selected at first. While the bubble or reading window is open,
  it also checks which app is in front, so it can hide itself.
- It reads text only after you tap the bubble, or hold it and then tap the text.
  It keeps the text in memory until you close the reading window and your place has been highlighted.
- The reading window doesn't show up in screenshots or recordings, and it closes when the screen turns off.
- It has no internet permission and doesn't pass your text on to other apps.
- Only your app selection, the speed and the bubble position are stored, never the text you read.

You don't have to take my word for it:

- **On your device:** open the app info of Pivotword and look at its permissions. Internet access isn't listed.
- **In the APK:** `aapt2 dump permissions pivotword-1.5.apk` lists no permissions at all.
- **In the code:** see the [manifest](app/src/main/AndroidManifest.xml) and the
  [service that reads the text](app/src/main/java/io/github/lbruegg/pivotword/ReaderService.kt).
- **Your download:** the release page shows the SHA-256 checksum of the APK.

## Limitations

- Tested on one Android 17 tablet and emulated phones with Android 6, 9, 11 and 16 so far, not yet on a real phone.
- Very old browsers, such as the one that came with Android 6, don't offer the text of web pages in a readable form.
- Text has to be available to accessibility services. Apps that draw pages as images won't work.
  The same goes for apps that offer their text only as a description, such as many Flutter apps.
- On Android 7 and older, and in apps that don't tell where each letter is, a chosen starting point and the highlight
  are estimated. They can be off by a sentence or so. In the middle of a paragraph longer than the screen,
  there is no highlight on Android 7 and older, and a chosen starting point can be far off.
- To show your place, pausing or closing can scroll back up to two pages.
- ↶ searches upwards past everything you have read since you chose the new spot, plus a few pages, and then
  a few pages downwards. If you tap pause or close the window meanwhile, it scrolls back to where you were.
  If ↶ can't find the previous spot, scroll closer to it and tap ↶ again.
- Reading may go on while the notification shade is open.
- If the reading window covers the highlighted word, move or close the window to see it.
- On web pages, menus and captions that are on screen are read as well. If a fixed bar changes its text while
  scrolling, such as a progress display, some paragraphs may be repeated.
- It scrolls down, but doesn't turn pages sideways. In a paged reader, turn the page yourself and press play.
- Languages written without spaces or from right to left are not supported.

## Build

You need JDK 17 and the Android SDK (platform 35).
Point `ANDROID_HOME` at your SDK, or set `sdk.dir` in `local.properties`.

```bash
./gradlew testDebugUnitTest installDebug
```

The debug build installs next to the released app as a separate app.

## License

Copyright (C) 2026 lbruegg

Pivotword is free software under the [GNU General Public License, version 3](LICENSE).
You may use, change and share it. If you distribute it or a modified version, you have to pass on the source code
under the same license.
