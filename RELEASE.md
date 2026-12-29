<!-- 4.0 - Copyright (C) 2026 Stouthart. All rights reserved. -->

# Release notes

Highlights per version, newest first.

## 4.0 - December 2026

- **A new output pauses:** a DAC plugged in or headphones that connect while the music plays pause it, as unplugging them does, so it doesn't go on there at that device's volume. Android moving the stream to a direct output another app let go of plays on.
- **Play at once on a DAC:** a Play after a pause, where no silence goes ahead of the sound, plays on with what the output holds, without reading the track again. A seek asked for during the pause plays from its place, with nothing of the old place first.
- **Bit-perfect means bit-perfect:** `Direct` shows for a lossless track of up to 24 bits on the direct output, as it is. A lossy track, one of more than 24 bits, or a FLAC file that doesn't tell its depth shows `Output` at the same rate, also in green.
- **A station plays on:** where its connection breaks or its server ends it after it was still sending sound at ten seconds, it is asked for anew, without a place to go on from, as some stations' servers refuse one. A file played by itself whose server tells its size is no station: a break is tried once more from where it was.
- **Steadier streaming:** the read-ahead is filled in parts of up to 16 KB, not a few bytes at each read, and the output's rate is read again without holding up the sound.
- **Play where Android refuses the audio,** as while another app holds it, answers a controller that it failed, not that there is nothing to play.
- **A .local name:** a command that asks for the device by its name on the local network, as `phone.local`, is answered.
- **The queue's own address** has no description of its own, as at a speaker: its tracks have theirs.
- **Songs, not tracks:** the library counts songs, as `1,234 songs · 98 albums`, and a failure says `Couldn't find`, `Couldn't connect to`, `The song is gone` or `Couldn't read that song`.
- **A track taken out of the queue while stopped** takes its place in it along: the same song further on starts at its beginning.

## 3.5 - December 2026

- **The Resync delay only where it's needed:** over Bluetooth it plays at each start, as before; elsewhere, as on a USB DAC, only where the music goes to another output or at another rate, and where Android can't tell where it goes. A pause and Play, or a seek, on a DAC is heard at once. A silence cut short, as where Android lets go of the stream meanwhile, plays again in full at the next start.
- **The queue stays readable for every controller:** a track's description that isn't whole XML, as one with a bare `&`, or that writes its tags in a form the queue's listing doesn't know, is left out of what a controller reads of the queue. The track stays, with its address.
- **Safer as a room:** a caller has eight commands under way at most, the room 32, so one can't keep the others out; the device itself is never fetched, by any name or number, nor where a server's move would lead there. A server whose name starts with `127.`, as `127.radio.example`, plays as any other.
- **Quicker answers while it plays:** a controller's read of the queue is put together without holding up the player, and adding tracks answers with the queue's new size at once.
- **A DAC by its own name:** `Cayin RU7`, not `USB-Audio - Cayin RU7 Playback`, on Now Playing and in SoDeck.
- **A stream without a title** shows its server's name on Now Playing and in the mini player, as it did in the media controls, not its full address.

Upgrading from 3.4: nothing to do.

## 3.4 - December 2026

- **Play next plays next, with Shuffle on too:** tracks a controller adds to play next come right after the one that plays, in their own order.
- **A track that breaks off goes on from there:** where the Wi-Fi drops or the server stops, the next Play goes on from where the track was. A WAV stream that can only start over after its connection broke stops, as its samples could come out as loud noise.
- **A track's underruns are its own:** a track stopped while it was still busy can't add its count, or its output's rate, to the next one, and a track whose output Android let go of keeps its count as it plays on. The notification changes only where what it shows does, so a stretch of underruns doesn't keep Android from showing the next track there.
- **A steady Now Playing:** it stays open, and so do the media controls, as a controller plays something else; its buttons keep their place while a track loads; a cover stays until the next track's is there; and in a short window the cover gives way to the controls, which can scroll if they still don't fit.
- **The media controls:** Next while paused goes to the next track and stays paused, with the controls in place; Next is there only where a track follows; and a stream without a title shows its host, not its full address.
- **A track's length in SoDeck** shows while the track loads or is stopped, too.
- **An empty queue in SoDeck** has Previous, Play and Next grayed out, as a Sonos room's.
- **Taps at the right edge of a long list count,** as on the queue's ⊖: only the scroll handle itself takes a drag there.
- **Pages keep their place:** the library's pages, the queue and Settings stay where they were scrolled to as the Appearance changes, and the library's tabs stand while it loads.
- **Settings shows the room's address as it is,** also as the device moves to another network with Settings open.
- **TalkBack** says which track in a list is the one that plays, and reads the time bar as `1:02 of 3:45`.
- **A tablet turns with you** after a split screen, too.
- **A broken file fails alone:** one that asks for more memory than there is ends with a note, and SoPlay stays up.
- **Lighter on the battery:** the place in a long track is written once every 5 seconds, and a paused player sleeps until it's needed.

Upgrading from 3.3: nothing to do.

## 3.3 - December 2026

- **SoDeck chooses Qobuz's quality:** as a track starts, the room tells SoDeck the highest sample rate its output takes as it is: for a USB DAC the highest it takes at 24-bit, for Bluetooth 96 kHz, else 48 kHz. SoDeck asks Qobuz by that, as before: up to 24-bit 192 kHz above 96 kHz, else up to 24-bit 96 kHz. Needs SoDeck 5.3: with an older one, a Qobuz track comes in the service's own quality.
- **A track at another rate is told to Android:** as it starts, and as the first track's rate is known where that track took a while to open, an app that sets the headphones' Bluetooth codec to the music's rate sees the change within seconds, rather than only once something else changes. SoPlay plays as before.
- **The output's rate shows as it changes:** while a track plays, a change of the rate its output runs at, as the headphones' Bluetooth codec set to another rate, shows on Now Playing and in SoDeck within five seconds, rather than within a minute. Only the rate is looked at, a number Android keeps in SoPlay itself, so playing isn't held up.
- **A ⊖ from an old queue page does nothing:** a track a controller takes out of the queue goes only while the queue is as the controller last read it. Where it changed since, as from the device's screen, or SoPlay started again since, nothing goes, rather than the track now in that place, and SoDeck 5.3 says so in a note.

Upgrading from 3.2: nothing to do.

## 3.2 - December 2026

- **Qobuz in the quality the output takes:** a Qobuz track SoDeck plays to the room comes in up to 24-bit 192 kHz where the music goes to a USB DAC that takes 24-bit 176.4 or 192 kHz as it is, else in up to 24-bit 96 kHz, the most Bluetooth's LDAC takes. A DAC plugged in counts from the next track. The queue shows no format for such a track; Now Playing shows the one that came. Needs SoDeck 5.2.
- **Twice the read-ahead for such a track at up to 24-bit 192 kHz,** as it takes up to twice the bytes a second.
- **Now Playing follows the output:** where the music moves to another device as it plays, as a DAC plugged in, its line names that device within half a second.
- **Only other devices reach the room:** a command over mobile data or a VPN is refused, and so is one from an app on the device itself, by any of the device's addresses. Settings shows the address on the Wi-Fi or the cable, never a VPN's.
- **A controller reads the queue 100 tracks at a time,** as from a speaker, fewer where long descriptions would make an answer of over 6 MB. A track's description that holds another track is left out of it.
- **Fetches carry SoPlay's name and version,** for the tracks, radio streams and covers a controller hands it.
- **Permissions:** on Android 17, once the local network is refused for good, **On** opens Android's page for SoPlay, where the switch is. A question Android breaks off counts as no answer rather than a refusal, for the music too.
- **Lighter on the device:** 24-bit samples are packed in bulk, silence and the public player reuse their buffers, and at most 48 covers wait to be read, the oldest dropped first. After the library is read again, a cover dropped from that wait is still read anew when it shows.
- **Small things:** a pill's text stays on one line, the question before clearing the queue has **Clear**, and a missing permission reads `SoPlay needs Music and audio`.

Upgrading from 3.1: nothing to do.

## 3.1 - December 2026

- **The room says it's here:** as it comes up, and as the device's address changes, it tells the network so, three times over three seconds; as it goes off, that it goes. SoDeck 5.1 lists the room or drops it at once, rather than at its next search.
- **The track that plays stays in view:** while it shows, the queue and a list of tracks follow it as it moves on or back, just far enough, up or down; a list you scrolled away from it stays where it is.

Upgrading from 3.0: nothing to do.

## 3.0 - December 2026

- **The room tells SoDeck of each change:** a controller can follow what plays and the volume, as at a Sonos speaker, and SoDeck 5.0 then reads the room as something changes rather than every few seconds. A change on the device itself, from its screen, its volume keys or the headphones' buttons, shows in SoDeck at once, and so does the room going off. In between, the device's Wi-Fi is left at rest, and on most devices with it the Bluetooth that shares its radio. An event has two seconds from setting out or doesn't go, a slow controller holds up no other, and a controller that takes none three times in a row is told no more.
- **Shuffle keeps its order** over the next start: what has played doesn't come round again.
- **Far less writing:** the queue is written when it changes, not at every track, pause and seek; the place in it goes to a small file of its own. A queue of 10,000 tracks wrote 8.6 MB at each.
- **Steadier playback:** the player's own thread goes before the screen's drawing and the fetches, and a burst of changes, as underruns on a weak Bluetooth link, updates the screen, the notification and SoDeck once.
- **Large font sizes:** album tiles keep their line under the title, Settings' choices keep their units and its buttons their words, and the mini player leaves the last row clear. A failure on Now Playing has two lines, so its reason shows whole.
- **Counts read 1,733**, in Settings as in the heads.
- **The queue's ⊖** takes a tap within 48 dp, so a near miss no longer plays the track.
- **TalkBack** reads a page's head before its list, a disc's line as a heading, and SoPlay's name in the head once.
- **A tablet turned** gives Now Playing the width of its new side.
- **Safer room:** a controller can't fill the device's memory with a queue of huge descriptions, a file can't with a sample of gigabytes, and a volume step past 100 no longer mutes. The README says plainly which networks the room answers.
- **The room is followed over a new start** of the app or the device: the followings are kept in a file, with their events' numbers, and as the room comes up each is told, the volume's too. They aren't backed up or carried to another device.
- **The volume:** after the output's rate on Now Playing, in gray, Android's media volume, as `Direct 44.1 kHz · Vol 67%`; it follows the volume keys, and mute. The underruns come before the output's name, so a long name is what the line cuts short.
- **The queue's covers:** a track a controller queued from the network shows its cover in the queue too, as on Now Playing. One that didn't come, as while the controller started anew, is asked for again when its row shows again, and those covers no longer hold up the library's.
- **The queue's ⊖ on the playing track** plays the next one, as a Sonos room does; paused, or on the last, it stops as before. **Clear queue**'s question sits in the middle of the screen, and an empty queue's message has the library's margins.
- **Smaller fixes:** on an Android whose player SoPlay doesn't know, the direct output is tried once, not at each track, which cost memory every time; a track set to play that played to its end starts over at the next start; a discovery search the room can't read no longer ends its answers to the next ones; `The track is gone` and `Can't read that track`, as the rest of the app says track.

Upgrading from 2.2: nothing to do. The queue, its place, shuffle and repeat stay as they were; at the first change they are written in 3.0's way, and a shuffle's order is kept from then on.

## 2.2 - December 2026

- **Another app that plays gets the output:** SoPlay pauses and lets go of it, as a device may have one direct output, and Play goes on from where the track was. A call, or another app's sound of a moment, only pauses it, as before.
- **A stream Android lets go of plays on:** as another app that held the direct output stops, Android may move the music and drop SoPlay's stream, where Now Playing said `Couldn't play that`. SoPlay opens another, on that output once it is free, and goes on from where the track was heard.
- **The head on a phone:** the first page shows SoPlay, in green, as its tabs name the list, and Now Playing and Settings have `SoPlay ›` before their name wherever it fits whole, not only on a tablet.

## 2.1 - December 2026

- **A tap on the head or the mini player stays there:** one beside their buttons no longer reaches the row or choice scrolled under them.
- **A seek a little ahead in an M4A file plays,** as one by Quick skip: it was silent until a pause or a seek elsewhere.
- **A pause on the direct output holds the track,** also where it comes as a write waits for room, which could end the track.
- **Stations and covers that moved to https** play and show: an address that has moved is followed, five moves at most, never from https down to http.
- **A station whose connection breaks** plays on from what its server sends when it's fetched once more.
- **Stop and Next while the direct output opens** no longer wait for it, and leave the next track no wait of its own.
- **The queue is kept whole:** written to a new file that takes the old one's name once it's on the storage, so a sudden end of the device can't leave an empty one; a long queue is taken in an instant and written after, and holds up nothing.
- **A tag with a control character** no longer makes a controller refuse what the room answers: the character is left out.
- **TalkBack** says each page's name as it comes, the head's name as a heading, Shuffle and Repeat as On, Off, All or One, and the mini player by its track.
- **A smaller app and a quicker library:** the APK is 242 KB, from 270, names sort by keys made once, and playlist files are matched against the library only where there are playlists.

## 2.0 - December 2026

- **The library's choices as tabs:** Albums, Artists, Genres, Songs and Playlists under the head are tabs, with a line under the chosen one, and a tap goes there at once, with no slide first; the head is 16 dp lower.
- **Why a track didn't play:** where Now Playing said only `Couldn't play that`, it now says what the error told: a certificate that doesn't cover the server's address, isn't trusted, has expired or isn't valid yet, a secure connection that failed in another way, a server that can't be found or reached, doesn't answer or answers with an error such as 404, a song that is gone or can't be read, or another app holding the audio. What the error doesn't tell still reads `Couldn't play that`.
- **Large covers from a controller** show: up to 8 MB, where a picture over 4 MB showed none, and a download that breaks off is tried again.

## 1.5 - December 2026

- **A quicker change of track** on the direct output: a tap on another track, Next and Previous keep the output open for a track of the same rate, depth and channels, which saves the half second Android takes to free it.
- **Previous:** from 0:06 on it goes back to the track's start, and at any time where no track comes before it; the media controls and headset keys too.
- **Artists sort past a leading "The",** with their names shown whole.

## 1.4 - December 2026

- **Your place in the library stays** when it is read again, as after a new photo or download on the device.
- **Shuffle keeps its order** as tracks are added to the queue or taken out of it.
- **An artist written in two ways,** as in capitals and not, is one artist.
- **Covers:** after a fast scroll those in sight come first, and a changed one shows without a restart.
- **The Sonos room** is also found when the Wi-Fi comes up after it, stays off mobile data, and refuses a caller that asks for the device by a name.
- **A seek on a server that sends only whole files** goes to its place instead of ending the track.

## 1.3 - December 2026

- **One head on every page:** SoPlay's icon, a way to the library, then where you are, as `Genres › Jazz` or, on a tablet, `SoPlay › Albums`, with no Back arrow: Android's back goes back. Now Playing, the queue and Settings end on a ✕, and the queue's button stands before Now Playing's.
- **Clear:** a button in the queue's head that empties the queue, after asking.
- **The library's choices stay:** an artist's, a genre's, a playlist's and an album's page keep Albums, Artists, Genres, Songs and Playlists under their head, the one you came through marked; a tap goes to that list.
- **An album's page is its tracks,** in one list, as a genre's and a playlist's are, each with its number before its name; a tap on one plays the album from there.
- **More on a track's line:** under its name the artist, the length and the format, as `FLAC 44.1 kHz 16-bit` or `MP3 320 kb/s 44.1 kHz`, on an album's page, under Songs, genres and playlists, and in the queue.
- **One track out of the queue:** the minus in a circle at the end of its line.
- **Genres before Songs:** the library's choices read Albums, Artists, Genres, Songs and Playlists.
- **Play all:** a button in the head of an album's, a genre's and a playlist's page, and under Songs, that plays the whole list.
- **A phone's mini player has Play alone:** held upright it leaves Previous and Next to Now Playing, and the title has their room.
- **Counted in the head:** after the name, the first page shows how many its list holds, an artist's page how many albums, and an album's, a genre's and a playlist's page and the queue how many tracks.
- **A tap in the queue starts only the track tapped:** where a controller has changed the queue since the list showed it, the tap does nothing.
- **A broken track description is read at once:** one a controller sends with tags that never close doesn't hold up SoPlay.

## 1.2 - December 2026

- **A genre opens its tracks:** a list as under Songs, each with its cover, where a tap plays that track with the genre's tracks in the queue's place. The list of genres counts tracks.
- **Playlists:** a fifth choice in the library lists the playlist files in the music folder (M3U, PLS, WPL and XSPF), and each opens to its tracks in the file's order. Where a screen has no room for the five choices, their row scrolls sideways.
- **Quick skip:** a setting (Off, 5, 10, 15 or 30 seconds) that puts two skip buttons beside Play on Now Playing.
- **Long tracks go on where you left them:** a track of 15 minutes or longer, as a podcast's episode, keeps its own place, also after other tracks have played.
- **A handle for long lists:** drag it to go through a long list or the album tiles at once.
- **Swiped away, it is closed:** swiping SoPlay away from the recent apps stops what plays or is paused, keeps its place, and shuts the Sonos room until the app is opened again, with the setting left as it was. Home and Back leave the music and the room going.

## 1.1 - December 2026

- **A head that tells where you are:** an artist's, a genre's and an album's page name the level above before their own name, as `Genres › Jazz`, and a tap on it goes back there. The gear for Settings is on each of these pages too.
- **Rescan** in Settings has Android look through the Music folder again, for music that came in a way Android didn't notice. An album or a list that is open shows what the new read has of it, and closes when its music is gone.
- **Albums and genres in one piece:** files of one album that are in different folders are one album when its title and artist are the same, and a genre written as "Podcast" in one file and "podcast" in another is one genre.
- **A seek in an MP3 file lands where it was asked,** and so does a resume: Android's parser hands on its samples with the times of where it read before the seek, and SoPlay sets them right. In a file of one bit rate a seek goes by that rate, exact to a frame.
- **The lines under the track:** a format that isn't lossless shows its bit rate in place of a depth, as `MP3 320 kb/s 44.1 kHz`. The output's rate is green at the track's own rate and orange at another, with the name Android has for the output in gray after it.
- **The room keeps to the Music folder:** of the device's own files, a controller gets the covers of those in the Music folder alone, and can hand the room no other to play.
- **The text is Roboto on every device,** also where a device's theme has a font of its own.
- **A library that can't be read says so,** with a button to try again. A seek while a track is paused is kept, and a fetch from a server that fails ends that track, not the app.

## 1.0 - December 2026

The first version: a player for the device's own music that can also be a Sonos room.

- **A library of the device's own music:** one folder, chosen in Settings, by album, artist, song and genre, with covers.
- **A file on the device plays as a track from a server does:** past the mixer where the device has a direct output, at the track's own rate, its samples unchanged, without a gap between tracks of one format.
- **A mini player and Now Playing:** the cover, the track, its format and what the output does with it, a time bar that seeks, shuffle and repeat, and the queue.
- **The Sonos room is a setting,** off at first. On, a controller finds the device as a room, plays to it, and shows and steers what plays from the device's library.
- **The player outlives the room:** it is there from the app's start, with the queue it had, whether the room is on or off.
