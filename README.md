<div align="center">

<img src="assets/brand/app_logo_wordmark.png" alt="Nuvio" width="300" />

# Nuvio Enhanced for Android TV

A personal build of Nuvio for the TV, with more trackers.

</div>

> [!IMPORTANT]
> **This is a personal project, made for my own use.** It is not an official Nuvio release and is not affiliated with or endorsed by NuvioMedia, tapframe or homelessbrian. There is no support.
>
> Looking for the app itself? Please use the original projects:
> - **[Nuvio TV](https://github.com/NuvioMedia/NuvioTV)**, the official app
> - **[Nuvio + IPTV](https://github.com/homelessbrian/NuvioPlusIPTV)** by homelessbrian, which this build is based on

## Why this exists

I use Nuvio Enhanced, my own fork of Nuvio, on my phone, and wanted the same experience on my TV. This build takes homelessbrian's Nuvio + IPTV and connects its trackers with the same client IDs as Nuvio Enhanced, so the phone and the TV sign in as the same app.

## What is different from Nuvio + IPTV

- **More trackers:** AniList, WeTrakr and PublicMetaDB, next to Trakt, Simkl and MDBList.
- **The same client IDs as Nuvio Enhanced.** The one exception is signing in to AniList from a phone, which needs a client ID of its own. PublicMetaDB uses your own API key.
- **AniList sign-in** from a phone with a QR code, or on the TV itself.
- **Its own name, icon and package** (`com.nuvio.tv.enhanced`), so it installs next to Nuvio and Nuvio + IPTV.
- **In-app updates** from this repository's [releases](https://github.com/luqmanfadlli/NuvioTV/releases).

Everything else is the work of the projects below. For the features and how to use them, see the [Nuvio + IPTV README](https://github.com/homelessbrian/NuvioPlusIPTV#readme).

## Credits

- **[Nuvio](https://github.com/NuvioMedia/NuvioTV)** by [tapframe](https://github.com/tapframe) and the NuvioMedia contributors: the original app, and the foundation of all of this. You can [support Nuvio here](https://nuvio.tv/support).
- **[Nuvio + IPTV](https://github.com/homelessbrian/NuvioPlusIPTV)** by [homelessbrian](https://github.com/homelessbrian) and its contributors: Live TV, Sports, On Demand, Recordings, NuTube, Music and much more. You can [support homelessbrian here](https://ko-fi.com/homelessbrian).

Nuvio + IPTV in turn builds on the work of others, whose code and data are also in this build:

- [ghbarker](https://github.com/ghbarker): the built-in VPN, Multiview and Stalker / Ministra portals
- [CiroHoodLove](https://github.com/CiroHoodLove) and [dwk001](https://github.com/dwk001): the Live TV and Sports design, and Sports and guide speed work
- [Nuvio One](https://github.com/zoga2o3-ops/Nuvio-One) by zoga2o3-ops, samde and contributors, [BitChord](https://github.com/kushagrasinghx/BitChord) by Kushagra Singh and contributors, and SmartTube's MediaServiceCore by Yurii Liskov and contributors: NuTube and Music (see the [media credits](MEDIA_CREDITS.md))
- [SponsorBlock](https://sponsor.ajay.app/) and [DeArrow](https://dearrow.ajay.app/) by Ajay Ramachandran and their communities
- [NuvioTV-Lite](https://github.com/hackerslash/NuvioTV-Lite) by hackerslash and contributors, and [Nuvio Arc](https://github.com/Ysosrs123) by Ysosrs123
- [Comskip](https://github.com/erikkaashoek/Comskip) by Erik Kaashoek and contributors, with [Argtable3](https://github.com/argtable/argtable3) and [FFmpeg](https://ffmpeg.org/)
- [Olaf](https://github.com/JorenSix/Olaf) by Joren Six (AGPL-3.0) and [nuvio-openings](https://github.com/david325345/nuvio-openings)
- [iptv-org](https://github.com/iptv-org) and [tv-logos](https://github.com/tv-logo/tv-logos) for channel logos
- ESPN, [TheSportsDB](https://www.thesportsdb.com), HockeyTech, MLB, sporting-events.org, [TVmaze](https://www.tvmaze.com) and [TMDB](https://www.themoviedb.org) for data and pictures

This project isn't affiliated with any of them. Names and logos belong to their owners.

## Issues

Please don't report problems with this build to the Nuvio or Nuvio + IPTV teams. If a problem also happens in their own app, report it there.

## Legal

This app is a client-side player. It hosts and distributes no media, and comes with no channels, playlists or content sources. Only use sources you own or are authorized to access.

Licensed under the [GNU General Public License v3.0](LICENSE), like Nuvio and Nuvio + IPTV.
