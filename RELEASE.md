<!-- 1.1 - Copyright (C) 2026 Stouthart. All rights reserved. -->

# Release notes

Highlights per version, newest first.

## 1.1 - December 2026

- **A head that tells where you are:** an artist's, a genre's and an album's page name the level above before their own name, as `Genres › Jazz`, and a tap on it goes back there. The gear for Settings is on each of these pages too.
- **Rescan** in Settings has Android look through the Music folder again, for music that came in a way Android didn't notice. An album or a list that is open shows what the new read has of it, and closes when its music is gone.
- **Albums and genres in one piece:** files of one album that are in different folders are one album when its title and artist are the same, and a genre written as "Podcast" in one file and "podcast" in another is one genre.
- **A seek in an MP3 file lands where it was asked,** and so does a resume: Android's parser hands on its samples with the times of where it read before the seek, and SoPlay sets them right. In a file of one bit rate a seek goes by that rate, exact to a frame.
- **The lines under the track:** a format that isn't lossless shows its bit rate in place of a depth, as `MP3 320 kb/s 44.1 kHz`. The output's rate is green at the track's own rate and orange at another, with the name Android has for the output in grey after it.
- **The room keeps to the Music folder:** of the device's own files, a controller gets the covers of those in the Music folder alone, and can hand the room no other to play.
- **The text is Roboto on every device,** also where a device's theme has a font of its own.
- **A library that can't be read says so,** with a button to try again. A seek while a track is paused is kept, and a fetch from a server that fails ends that track, not the app.

## 1.0 - December 2026

The first version. SoPlay starts from SoLite 1.4, whose player and Sonos room it has, and adds the device's own music.

- **A library of the device's own music:** one folder, chosen in Settings, by album, artist, song and genre, with covers.
- **A file on the device plays as a track from a server does:** past the mixer where the device has a direct output, at the track's own rate, its samples unchanged, without a gap between tracks of one format.
- **A mini player and Now Playing:** the cover, the track, its format and what the output does with it, a time bar that seeks, shuffle and repeat, and the queue.
- **The Sonos room is a setting,** off at first. On, a controller finds the device as a room, plays to it, and shows and steers what plays from the device's library.
- **The player outlives the room:** it is there from the app's start, with the queue it had, whether the room is on or off.
