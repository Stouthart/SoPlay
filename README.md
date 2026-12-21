<!-- 3.1 - Copyright (C) 2026 Stouthart. All rights reserved. -->

# Play the music on your Android device, past the mixer

A small Android music player for the files on a phone or tablet. SoPlay hands each track to Android at the track's own sample rate, its samples unchanged. Where the device has a **direct output** for the headphones or DAC in use, the music skips Android's mixer, and with it the resampling. With its **Sonos room** turned on, the same player is a room on your home network too: a controller plays to it as it plays to a **Sonos** speaker, and shows and steers what the device plays from its own library.

<p align="center"><img src="docs/screenshot-legion.jpg" width="400" alt="SoPlay on a Lenovo Legion Tab held upright, in light mode: a genre's page, with SoPlay's icon, Genres › and the genre's name, its number of tracks, Play all and the gear in its head, and under them Albums, Artists, Genres, Songs and Playlists as tabs, a line under Genres; the genre's tracks, each with its cover, its title, and its artist, length and format, the one that plays in green; and at the foot the mini player, with that track's cover, title, artist and album, a line along its top for how far the track is, and Previous, Pause and Next"> <img src="docs/screenshot-legion-settings.jpg" width="400" alt="SoPlay on a Lenovo Legion Tab held upright, in dark mode: Settings, with SoPlay's icon, SoPlay › Settings and the ✕ in its head; Music library, with the Music folder, its number of tracks and albums, Choose folder and Rescan; Sonos room, with the device's name, its first part blurred, and its IP address, Off and On with On chosen, and Ready for a controller in green beside a check; App settings, with Read-ahead buffer at 1 MB, Resync delay at 250 ms, Media controls on and Quick skip at 15 s; and at the foot the mini player, with a track's cover, title, artist and album, a line along its top for how far the track is, and Previous, Pause and Next"></p>

This is **version 3.1**. The [release notes](RELEASE.md) list what each version changed.

## What it does

- **Your music, by album, artist, genre, song and playlist.** The library is one folder, the device's `Music` folder until you choose another, with the folders in it. Albums show as tiles with their covers, artists as a list that opens to their albums, genres and playlists as lists that open to their tracks, and songs as one list of every track with its cover. The artists' list sorts a name by what follows a leading "The". A tap on a track in the songs' list, a genre's or a playlist's plays it, with that list in the queue's place; of a list over 10,000 tracks, the queue takes 10,000 from that track on. The five are tabs under the head, a line under the chosen one; where a screen has no room for them, their row scrolls sideways, with the chosen one in its middle. Android's own index of the device's music tells what is there and what the tags say, so SoPlay scans nothing itself, and a file you add shows once Android has seen it; **Rescan** in Settings has Android look through the folder again.
- **Your playlist files:** the `.m3u`, `.m3u8`, `.pls`, `.wpl` and `.xspf` files in the library's folder, each under its file's name, with its tracks in the file's order. SoPlay reads files of up to 4 MB and changes none.
- **A head that tells where you are:** every page's head starts with SoPlay's icon, which goes to the library, then the level above, as in `Genres › Jazz`, and the page's own name; a tap on the level above goes there. On Now Playing and Settings the level above is `SoPlay ›`, shown where it fits whole, and in the queue it is `Now Playing ›`. Where the two don't fit, the shorter stays whole and the longer ends in …; a screen too narrow for both shows the page's own name alone. The first page has `SoPlay ›` before its list's name, as in `SoPlay › Albums`, where it fits whole on a screen as wide as a tablet's; narrower, it shows SoPlay alone, in green, as the tabs name the list. After the name, the first page counts what its list holds, an artist's page its albums, and an album's, a genre's and a playlist's page and the queue their tracks. The gear at the head's end opens Settings from the first page and the pages opened from it, which keep the library's tabs under the head, with the one you came through marked; a tap on a tab goes to its list. Now Playing, the queue and Settings end on a ✕, back to where they were opened from. Android's back goes back a page from any of them.
- **Plays an album as it is:** its page lists its tracks in their order, each with its number before its name where every track has one. A tap on a track plays the album from there, and the album takes the queue's place. Tracks of one format follow each other without a gap.
- **Play all:** the button beside the gear on an album's, a genre's and a playlist's page and under Songs plays the whole list from the top, or with Shuffle on from any of its tracks; of a list over 10,000 tracks, the first 10,000.
- **A track's line:** in those lists and in the queue, a track's name has its artist, length and format under it, as `FLAC 44.1 kHz 16-bit`. The track that plays has its name in green. The queue opens at it; while it shows, the queue or the list follows it as it moves on or back, just far enough, up or down. A playlist doesn't guess between repeated copies of a track. A list scrolled away from the playing track stays where it is; with animations off, it moves at once.
- **As the track is:** 16-bit goes out as 16-bit, anything deeper as 24-bit, mono or stereo, at the track's own rate. FLAC, WAV, AAC and MP3, and whatever else Android's own readers and decoders take.
- **A mini player** at the foot of every page but Now Playing: the cover, the title with the artist and album, Play or Pause, with Previous and Next beside it except on a phone held upright, and a line on its top edge that shows how far the track is. A tap on the track opens Now Playing.
- **Now Playing:** the cover, the track, its format, what the output does with it, a time bar that seeks, Shuffle, Previous, Play or Pause, Next and Repeat, **Quick skip** if you set it, and the queue behind the button at its head. In the queue, which counts its tracks in its head and has each one's artist, length and format under its name, a tap on a track plays it, a track's ⊖ takes it out, and **Clear** empties the queue after asking; what plays from it then stops. Taking out the track that plays goes on with the next, as at a Sonos speaker; paused, or the last, it stops there. With Shuffle on, tracks added or taken out leave the others in their order: what has played doesn't come round again, and new tracks fall among those still to come.
- **Quick skip:** two buttons beside Play that skip back or forward 5, 10, 15 or 30 seconds, as chosen in Settings. Back stops at the track's start, forward past its end goes on to the next track, and taps in quick succession add up. They are grayed out where there is nothing to skip in, as with a radio stream.
- **Previous:** once the clock shows 0:06 or later it goes back to the track's start, before that to the track before. Where no track comes before, as on the queue's first track with Repeat off, it goes to the start at any time. A stream, which has no length, goes to the track before. The media controls and a headset's keys do the same. A controller's Previous goes to the track before, as on a speaker.
- **Long tracks go on where you left them:** a track of 15 minutes or longer, as a podcast's episode or a mix, starts where it was left, whichever track played in between. One played to its end, or left within 30 seconds of it, starts over, and so does one left in its first 3 seconds. Songs start at their beginning.
- **A handle for long lists:** while a long list or the album tiles scroll, a handle shows at the edge; drag it to go through the whole list at once.
- **Keeps its place:** the queue, the track it was at, shuffle with its order and repeat are there again at the next start, and so is the place in the track: where it paused, or within five seconds of where it played when the app ended without a pause, as when the device restarts.
- **A Sonos room, when you want one:** turned on in Settings, the device shows among a controller's rooms under its own name. The controller plays a music server's tracks and internet radio to it, and what plays from the device's own library shows there too, with its title, artist, album and format, and takes the controller's Play, Pause, Next, Previous, seek, shuffle and repeat. The room and the app share one queue and one player.

### What the lines under the track say

The first line is the format, as `FLAC 44.1 kHz 16-bit`, in green for a lossless one. A format that isn't lossless shows its bit rate in place of a depth, as `MP3 320 kb/s 44.1 kHz`: for a file on the device always, for a track from a server where the server tells it. Without a bit rate it shows its rate alone, as `AAC 44.1 kHz`. The second tells what Android does with the music:

| Line                                    | Meaning                                                                                                                    |
| --------------------------------------- | -------------------------------------------------------------------------------------------------------------------------- |
| `Direct 44.1 kHz`, in green             | The music is on the direct output, at the track's own rate: Android's mixer isn't in its way                               |
| `Output 44.1 kHz`, in green             | Through Android's mixer, which runs at the track's rate: not resampled                                                     |
| `Output 48 kHz`, in orange              | The mixer runs at another rate than the track's and converts the music                                                     |
| `Direct 96 kHz · Vol 67%`               | After the rate, in gray, Android's media volume, as a percent of its steps; it follows the volume keys                     |
| `Direct 96 kHz · Vol 67% · 2 underruns` | The output ran out of sound twice in this track, so there were gaps; the count is orange                                   |
| `Direct 96 kHz · Vol 67% · Cayin RU7`   | Last, in gray, the name Android has for what the music plays to, such as a USB DAC: a long one is what the line cuts short |

The line tells what Android does, not what comes after it: a Bluetooth codec set to another rate than the track's converts it all the same.

Where a track can't be played, the first line says why, in orange, when the error told it: `Certificate doesn't match 192.168.8.2` for a server reached by an address its certificate doesn't cover, `Certificate of nas.home isn't trusted`, `has expired` or `isn't valid yet`, `No secure connection to nas.home` where the handshake failed in another way, `Can't find` or `Can't connect to` a server, `nas.home didn't answer`, `nas.home answered 404`, `The song is gone` or `Can't read that song` for one on the device, and `Another app holds the audio`. Otherwise it reads `Couldn't play that`.

## Requirements

- **Android 14** or newer, on a phone or tablet with a 64-bit ARM processor
- Music in a folder of the device's own storage, or of a card in it
- For the Sonos room: a controller that finds it, **[SoDeck]** (as UPnP Deck, 2.2 or newer; 5.0 or newer for the room's events, 5.1 or newer for the room as it comes up or goes), on the same home network, the device over Wi-Fi
- To build it yourself: **JDK 21**, the **Android SDK** command-line tools with `platforms;android-37.0` and `build-tools;37.0.0`, and the **Android NDK**, whose compiler builds the app's one C file. The project brings its own Gradle.

[SoDeck]: https://github.com/Stouthart/SoDeck

## Building

```bash
echo "sdk.dir=$ANDROID_HOME" >local.properties   # the SDK's location
./gradlew assembleDebug
adb install app/build.nosync/outputs/apk/debug/app-debug.apk
```

A release build, `./gradlew assembleRelease`, needs the release key, named in a `keystore.properties` beside the project, and stops without it.

The build looks for the NDK's compiler where Homebrew puts it on a Mac (`brew install --cask android-ndk`). Elsewhere, name the folder that holds the NDK's `clang` in `local.properties`:

```bash
echo "ndk.bin=/path/to/ndk/toolchains/llvm/prebuilt/linux-x86_64/bin" >>local.properties
```

`./gradlew test` runs the unit tests of the library's index, of the queue, of the commands' reading and answering, of a server's answers to a seek, of an address that has moved, of a station and a file fetched again, of a fetch that fails, of where an MP3 file's table of places is, of what place a long track keeps, of what a playlist file lists and which tracks that is, of how a head's two names share its width, of what a track's line says, of what a caller may call this device, of a controller's following of the room, kept over a new start, and the events it is told, of 16-bit samples packed as 24-bit, of the silence ahead of the sound, and of when a stopped track's output is kept for the next one, on the computer.

## Setup

1. Open SoPlay and tap **Allow access**: Android asks whether the app may read the device's music.
2. Your music is elsewhere than in `Music`: tap the gear, then **Choose folder**, and pick the folder in Android's own picker.
3. Tap an album, then a track, or **Play all**.

Music that was copied to the device and doesn't show: tap the gear, then **Rescan**.

For the Sonos room: tap the gear and set **Sonos room** to **On**. On Android 17 the app first asks for access to the local network, without which nothing on the network reaches it. It also asks when it opens with the room on and without that access, as after an upgrade to Android 17. The card shows the device's name, which is the room's, and its address on the Wi-Fi. Only one app on a device can be such a room: where another has the room's port, the card says the port is in use.

The room stays up while SoPlay is in the background. To close it, swipe SoPlay away from the recent apps: opening the app brings the room back, with no setting to change.

## Settings

| Setting               | Choices                    | What it does                                                                                           |
| --------------------- | -------------------------- | ------------------------------------------------------------------------------------------------------ |
| **Music folder**      | A folder                   | The folder the library is read from, with the folders in it. **Rescan** has Android look through it again, for music that came in a way Android didn't notice, as a file copied with `adb push`. Choosing another folder closes the pages open under Settings, so closing Settings goes to the library |
| **Sonos room**        | Off, On                    | Whether controllers on the network find the device as a room. Off at first                             |
| **Read-ahead buffer** | 512 KB, 1 MB, 2 MB, 4 MB   | How much of a track on the network is fetched ahead of what plays. A file on the device needs none     |
| **Resync delay**      | 125, 250, 500, 1000 ms     | The silence the output plays ahead of the sound each time its stream starts, so headphones or a DAC lock onto it unheard |
| **Media controls**    | Off, On                    | Android's own player among the notifications and on the lock screen. The play and pause keys work either way |
| **Quick skip**        | Off, 5, 10, 15, 30 s       | How far Now Playing's two skip buttons go; Off, as at first, leaves them out                          |
| **Appearance**        | System, Light, Dark        | The app's colors                                                                                       |

## How it works

- **The library** is a question to Android's index of the device's music (MediaStore) for the chosen folder: the titles, artists, albums, genres, track numbers, lengths and formats it holds. The app groups them in memory: files of one album that are in different folders make one album when its title and artist are the same, and a genre or an artist written as "Podcast" in one file and "podcast" in another is one; covers are the pictures Android finds in or beside the files, read as the lists show them, those scrolled to last first. An album shows the cover of its first track that has one, a track in a list its own. Android's index has no genre for a file whose genre starts with a digit, as `80s Pop`: such tracks are under Unknown until their files name the genre otherwise. The question is asked again each time the app comes to the front and Android's index has changed since, after a folder is chosen, and after Rescan, for which the app hands Android the folder to scan. The library's list stays where it was scrolled to, and a cover that changed shows its new picture. An open album or list that is another in the new answer shows it as it is, and one that is gone closes. An answer that fails changes nothing: what was read before stays, and the next one tries again; with nothing read before, the page says so, with a button to try again. An answer for another folder than the chosen one is dropped.
- **A playlist** is read from its file each time the library is: Android's own list of a playlist's tracks is made when that file is read, and need not have what arrived after. A line names a file by its path, from the playlist's folder on or from the top; where no file is there, by a file name that one track of the library alone has, as Android matches them. A line is taken as it stands, not as an address: `Track%20One.mp3` is not `Track One.mp3`. A line that matches none of the library's tracks is left out, and a playlist with none of them isn't shown.
- **A track** is read where it is, cut into samples by Android's parser, decoded by Android's decoders where it needs it, and handed on unchanged, to the platform's own player with its direct flag set where the device has one for the output in use, else to Android's mixer.
- **A change of track** by hand, as a tap on another one or Next, keeps the direct output open for the new track where that has the same rate, depth and channels and the device in use is the same: Android takes about half a second to free an output before another stream gets it. The new track starts behind the Resync delay's silence, as any stream does. An output that no track takes within two seconds closes.
- **An address that has moved,** for a track or a cover, is followed to where its server says, five moves at most: to an https address, or from http to http, never from https down to http. Android's own following stops at a move from http to https, which a station that has moved gives on its old address.
- **A server that sends a file only whole,** from its start, can still be sought in where it tells the file's size: SoPlay reads up to the place first. A station, which has no size, is fetched once more where its connection breaks, and plays on from what its server sends then.
- **A seek in an MP3 file of one bit rate** goes by that rate, which is exact to a frame, and not by the table of a hundred places such a file may carry, which is seconds off in an hour's file. A resume seeks to where the track was heard, so it lands there too.
- **An MP3 file's times after a seek** are set by SoPlay: Android's parser hands on its samples with the times of where it was reading before the seek, so the first sample after one gets the time of the place sought to, and those after it follow. Without that the clock stays where it was after a seek back, and the sound lands too far after a seek forward.
- **Another app that plays** takes the audio: SoPlay pauses and lets go of its output, as a device may have one direct output and that app's sound needs it, and Play goes on from where the track was. A call, or another app's sound of a moment, only pauses it. A Play while that app still holds the direct output starts on the mixer; where Android then moves the music and lets go of SoPlay's stream, as the other app stops, SoPlay opens another, on the direct output once it is free, and plays on from where the track was heard.
- **The player belongs to the app, not to a screen:** a service keeps it going in the foreground while a track is loaded or the room is up, and is gone otherwise. Home, and Back from the library, leave what plays playing and the room up. Swiping the app away from the recent apps closes it: what plays or is paused stops and keeps its place, its media controls go, and the room shuts until the app is opened again, its setting as it was. SoPlay asks for no permission to notify, so its media controls are the one notification Android shows for it.
- **The room** is a small server on port 1400 that answers the commands a Sonos speaker takes, and a search of the network for the kind of device SoDeck looks for. Where the Wi-Fi comes up after the room, the room answers searches from then on. As it comes up, and as the device's address changes, it tells the network that it's here, three times over three seconds; as it goes off, that it goes, so a controller that listens lists it or drops it at once. A library track goes to a controller with a description made from its tags, and its cover at an address on the device itself. A track from elsewhere shows the cover its description names, a picture of up to 8 MB; where the connection for it fails, it is asked for again, three times in all, as long as that cover is the one wanted. A file of the device outside the Music folder is none of the room's: it has no cover there, and a controller can't hand it to the room to play. That is checked as a track comes in, not as it plays: the queue keeps the tracks it holds.
- **The room's events:** a controller can follow what plays and the volume, as at a Sonos speaker (UPnP eventing), and is told of each change: of what plays or how, of the volume or muting, the device's own keys and the headphones' included, and of the room coming up or going off. An event says only that something changed, with nothing in it, and the controller reads the room for what. It goes to the address that asked for it alone, from threads of their own, never the player's, to four followings at a time, one at a time to each and in turn, and changes that come while one waits are told with it. A following lasts as long as the controller asks, an hour at most, unless renewed, also while the room is off and over a new start of the app or the device, kept in a file of the app's own: as the room comes up again, its controllers are told, and read it; a controller has eight at most, the room 32. An event has two seconds from setting out, not counting a wait for its turn, or doesn't go, so a controller that is slow to answer holds up no other; one that takes none three times in a row, or answers that it holds no such following, is told no more.
- **The text is Roboto,** asked for by its own name: a device's theme can put a font of its own under Android's default name. A device without Roboto shows its system font.

## Permissions

| Permission                           | Why                                                                                                             |
| ------------------------------------ | --------------------------------------------------------------------------------------------------------------- |
| Music and audio                      | Reading Android's index of the device's music, and the files themselves                                         |
| Network access                       | For the Sonos room: fetching what a controller plays and its cover, and answering the controller                |
| Local network (Android 17)           | Android 17 keeps an app off the home network until you allow it; asked for when the room is on and lacks it     |
| Wi-Fi multicast                      | Hearing a controller's search of the network, which Wi-Fi keeps from apps otherwise                             |
| Foreground service (`mediaPlayback`) | Keeps the music playing, and the room answering, with the screen off                                            |
| Wake lock                            | Keeps the device awake while a track loads or plays                                                             |
| Audio settings                       | Asks Android's mixer for bit-perfect output to a USB DAC, where the public player is used and the DAC offers it |

SoPlay sends nothing of its own anywhere: it fetches the tracks, radio streams and covers a controller hands it, and tells a controller that asked for it of each change, and nothing else. With the Sonos room on it answers the network the device is on over Wi-Fi or a cable, from private addresses alone: a command from any other address is refused, as is one that comes over mobile data, or that asks for the device by a name instead of its address, as a web page's would. Android tells an app which network that is only with the location permission, which SoPlay doesn't ask for, so the room answers a café's or a hotel's Wi-Fi as it does the home network's, and the devices on the device's own hotspot: turn it off on a network you don't trust. The room has no login: anyone on that network, and any app on the device, can play, stop and set the volume there, as with a speaker. A controller's queue holds 10,000 tracks and 32 million characters of their descriptions at most, so none can fill the device's memory. Of the device's own files, the room takes from a controller those in the Music folder alone, and gives out no other file's cover. What the queue holds stays in it when another folder is chosen, and a controller can play that too.

## Credits

The icons are Google's Material Icons `check_circle`, `close`, `error`, `library_music`, `music_note`, `pause`, `person`, `play_arrow`, `playlist_play`, `queue_music`, `remove_circle_outline`, `repeat`, `repeat_one`, `replay`, `settings`, `shuffle`, `skip_next`, `skip_previous` and `speaker`, under the Apache License 2.0.

## License

Copyright (C) 2026 Stouthart. All rights reserved.

_The source code in this repository is free for personal use. However, it is NOT published under a software license. This implies - as stated in the [GitHub Docs] - that standard copyright law applies, meaning the owner retains all rights to the source code and no one may reproduce, distribute, or create derivative works from this work._

[GitHub Docs]: https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/customizing-your-repository/licensing-a-repository
