<!-- 1.1 - Copyright (C) 2026 Stouthart. All rights reserved. -->

# Play the music on your Android device, past the mixer

A small Android music player for the files on a phone or tablet. SoPlay hands each track to Android at the track's own sample rate, its samples unchanged. Where the device has a **direct output** for the headphones or DAC in use, the music skips Android's mixer, and with it the resampling. With its **Sonos room** turned on, the same player is a room on your home network too: a controller plays to it as it plays to a **Sonos** speaker, and shows and steers what the device plays from its own library.

This is **version 1.1**. The [release notes](RELEASE.md) list what each version changed.

## What it does

- **Your music, by album, artist, song and genre.** The library is one folder, the device's `Music` folder until you choose another, with the folders in it. Albums show as tiles with their covers, artists and genres as lists that open to their albums, and songs as one list of every track with its cover, where a tap plays that song with all songs in the queue's place. Android's own index of the device's music tells what is there and what the tags say, so SoPlay scans nothing itself, and a file you add shows once Android has seen it; **Rescan** in Settings has Android look through the folder again.
- **A head that tells where you are:** an artist's, a genre's and an album's page name the level above before their own name, as `Genres › Jazz`, and a tap on it goes back there. Where the two don't fit, the shorter stays whole and the longer ends in …; a screen too narrow for both, as a phone's, shows the page's own name alone. The gear at the head's end opens Settings from each of these pages.
- **Plays an album as it is:** Play starts it at its first track, a tap on a track starts it there, and the album takes the queue's place. Tracks of one format follow each other without a gap.
- **As the track is:** 16-bit goes out as 16-bit, anything deeper as 24-bit, mono or stereo, at the track's own rate. FLAC, WAV, AAC and MP3, and whatever else Android's own readers and decoders take.
- **A mini player** at the foot of every page: the cover, the title with the artist and album, Previous, Play or Pause and Next, and a line on its top edge that shows how far the track is. A tap on the track opens Now Playing.
- **Now Playing:** the cover, the track, its format, what the output does with it, a time bar that seeks, Shuffle, Previous, Play or Pause, Next and Repeat, and the queue behind the button at its head. In the queue, a tap on a track plays it.
- **Keeps its place:** the queue, the track it was at, shuffle and repeat are there again at the next start, and so is the place in the track: where it paused, or within five seconds of where it played when the app ended without a pause, as when the device restarts.
- **A Sonos room, when you want one:** turned on in Settings, the device shows among a controller's rooms under its own name. The controller plays a music server's tracks and internet radio to it, and what plays from the device's own library shows there too, with its title, artist, album and format, and takes the controller's Play, Pause, Next, Previous, seek, shuffle and repeat. The room and the app share one queue and one player.

### What the lines under the track say

The first line is the format, as `FLAC 44.1 kHz 16-bit`, in green for a lossless one. A format that isn't lossless shows its bit rate in place of a depth, as `MP3 320 kb/s 44.1 kHz`: for a file on the device always, for a track from a server where the server tells it. Without a bit rate it shows its rate alone, as `AAC 44.1 kHz`. The second tells what Android does with the music:

| Line                          | Meaning                                                                                      |
| ----------------------------- | -------------------------------------------------------------------------------------------- |
| `Direct 44.1 kHz`, in green   | The music is on the direct output, at the track's own rate: Android's mixer isn't in its way |
| `Output 44.1 kHz`, in green   | Through Android's mixer, which runs at the track's rate: not resampled                       |
| `Output 48 kHz`, in orange    | The mixer runs at another rate than the track's and converts the music                       |
| `Direct 96 kHz · Cayin RU7`   | After the rate, in grey, the name Android has for what the music plays to, such as a USB DAC |
| `Direct 96 kHz · 2 underruns` | The output ran out of sound twice in this track, so there were gaps; the count is orange     |

The line tells what Android does, not what comes after it: a Bluetooth codec set to another rate than the track's converts it all the same.

## Requirements

- **Android 14** or newer, on a phone or tablet with a 64-bit ARM processor
- Music in a folder of the device's own storage, or of a card in it
- For the Sonos room: a controller that finds it, **[UPnP Deck] 2.2** or newer, on the same home network, the device over Wi-Fi
- To build it yourself: **JDK 21**, the **Android SDK** command-line tools with `platforms;android-37.0` and `build-tools;37.0.0`, and the **Android NDK**, whose compiler builds the app's one C file. The project brings its own Gradle.

[UPnP Deck]: https://github.com/Stouthart/UPnP-Deck

## Building

```bash
echo "sdk.dir=$ANDROID_HOME" >local.properties   # the SDK's location
./gradlew assembleRelease
adb install app/build.nosync/outputs/apk/release/app-release.apk
```

The build looks for the NDK's compiler where Homebrew puts it on a Mac (`brew install --cask android-ndk`). Elsewhere, name the folder that holds the NDK's `clang` in `local.properties`:

```bash
echo "ndk.bin=/path/to/ndk/toolchains/llvm/prebuilt/linux-x86_64/bin" >>local.properties
```

`./gradlew test` runs the unit tests of the library's index, of the queue, of the commands' reading and answering, of a server's answers to a seek, of a fetch that fails, of where an MP3 file's table of places is, of how a head's two names share its width, and of 16-bit samples packed as 24-bit, on the computer.

## Setup

1. Open SoPlay and tap **Allow access**: Android asks whether the app may read the device's music.
2. Your music is elsewhere than in `Music`: tap the gear, then **Choose folder**, and pick the folder in Android's own picker.
3. Tap an album, then **Play** or a track.

Music that was copied to the device and doesn't show: tap the gear, then **Rescan**.

For the Sonos room: tap the gear and set **Sonos room** to **On**. On Android 17 the app first asks for access to the local network, without which nothing on the network reaches it. The card shows the device's name, which is the room's, and its address on the Wi-Fi. Only one app can be a room on a device: with SoLite's room on, SoPlay's says its port is in use.

## Settings

| Setting               | Choices                    | What it does                                                                                           |
| --------------------- | -------------------------- | ------------------------------------------------------------------------------------------------------ |
| **Music folder**      | A folder                   | The folder the library is read from, with the folders in it. **Rescan** has Android look through it again, for music that came in a way Android didn't notice, as a file copied with `adb push`. Choosing another folder closes the pages open under Settings, so Back goes to the library |
| **Sonos room**        | Off, On                    | Whether controllers on the network find the device as a room. Off at first                             |
| **Read-ahead buffer** | 512 KB, 1 MB, 2 MB, 4 MB   | How much of a track on the network is fetched ahead of what plays. A file on the device needs none     |
| **Resync delay**      | 125, 250, 500, 1000 ms     | The silence the output plays ahead of the sound each time its stream starts, so headphones or a DAC lock onto it unheard |
| **Media controls**    | Off, On                    | Android's own player among the notifications and on the lock screen. The play and pause keys work either way |
| **Appearance**        | System, Light, Dark        | The app's colors                                                                                       |

## How it works

- **The library** is a question to Android's index of the device's music (MediaStore) for the chosen folder: the titles, artists, albums, genres, track numbers, lengths and formats it holds. The app groups them in memory: files of one album that are in different folders make one album when its title and artist are the same, and a genre written as "Podcast" in one file and "podcast" in another is one genre; covers are the pictures Android finds in or beside the files, read as the lists show them. An album shows the cover of its first track that has one, a track in a list its own. The question is asked again each time the app comes to the front, after a folder is chosen, and after Rescan, for which the app hands Android the folder to scan. An open album or list that is another in the new answer shows it as it is, and one that is gone closes. An answer that fails changes nothing: what was read before stays, and the next one tries again; with nothing read before, the page says so, with a button to try again. An answer for another folder than the chosen one is dropped.
- **A track** is read where it is, cut into samples by Android's parser, decoded by Android's decoders where it needs it, and handed on unchanged, to the platform's own player with its direct flag set where the device has one for the output in use, else to Android's mixer.
- **A seek in an MP3 file of one bit rate** goes by that rate, which is exact to a frame, and not by the table of a hundred places such a file may carry, which is seconds off in an hour's file. A resume seeks to where the track was heard, so it lands there too.
- **An MP3 file's times after a seek** are set by SoPlay: Android's parser hands on its samples with the times of where it was reading before the seek, so the first sample after one gets the time of the place sought to, and those after it follow. Without that the clock stays where it was after a seek back, and the sound lands too far after a seek forward.
- **The player belongs to the app, not to a screen:** a service keeps it going in the foreground while a track is loaded or the room is on, and is gone otherwise. Swiping the app away leaves what plays playing; a track left paused, with the room off, lets go of its output and keeps its place.
- **The room** is a small server on port 1400 that answers the commands a Sonos speaker takes, and a search of the network for SoLite's kind of device, which is what UPnP Deck looks for. A library track goes to a controller with a description made from its tags, and its cover at an address on the device itself. A file of the device outside the Music folder is none of the room's: it has no cover there, and a controller can't hand it to the room to play. That is checked as a track comes in, not as it plays: the queue keeps the tracks it holds.
- **The text is Roboto,** asked for by its own name: a device's theme can put a font of its own under Android's default name. A device without Roboto shows its system font.

## Permissions

| Permission                           | Why                                                                                                             |
| ------------------------------------ | --------------------------------------------------------------------------------------------------------------- |
| Music and audio                      | Reading Android's index of the device's music, and the files themselves                                         |
| Network access                       | For the Sonos room: fetching what a controller plays and its cover, and answering the controller                |
| Local network (Android 17)           | Android 17 keeps an app off the home network until you allow it; asked for when the room is turned on           |
| Wi-Fi multicast                      | Hearing a controller's search of the network, which Wi-Fi keeps from apps otherwise                             |
| Foreground service (`mediaPlayback`) | Keeps the music playing, and the room answering, with the screen off                                            |
| Wake lock                            | Keeps the device awake while a track loads or plays                                                             |
| Audio settings                       | Asks Android's mixer for bit-perfect output to a USB DAC, where the public player is used and the DAC offers it |

SoPlay sends nothing of its own anywhere: it fetches the tracks, radio streams and covers a controller hands it, and nothing else. With the Sonos room on it answers the home network alone: a command from any other address is refused. The room has no login: anyone on that network can play, stop and set the volume there, as with a speaker. Of the device's own files, the room takes from a controller those in the Music folder alone, and gives out no other file's cover. What the queue holds stays in it when another folder is chosen, and a controller can play that too.

## Credits

The icons are Google's Material Icons `arrow_back`, `check_circle`, `error`, `library_music`, `music_note`, `pause`, `person`, `play_arrow`, `queue_music`, `repeat`, `repeat_one`, `settings`, `shuffle`, `skip_next`, `skip_previous` and `speaker`, under the Apache License 2.0.

## License

Copyright (C) 2026 Stouthart. All rights reserved.

_The source code in this repository is free for personal use. However, it is NOT published under a software license. This implies - as stated in the [GitHub Docs] - that standard copyright law applies, meaning the owner retains all rights to the source code and no one may reproduce, distribute, or create derivative works from this work._

[GitHub Docs]: https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/customizing-your-repository/licensing-a-repository
