# FeedLock — fork santaera

Fork di [caasion/FeedLock](https://github.com/caasion/FeedLock) (MIT). Differenze rispetto all'originale:

- **Storie disponibili**: sulla Home il feed viene coperto ma la barra delle Storie resta visibile e utilizzabile.
- **Reel bloccati**: aprendo la tab Reel si torna automaticamente alla Home.
- **Esplora coperto**: la griglia di Esplora è nascosta, ma la barra di ricerca funziona (i risultati si vedono).
- **Liberi**: DM, visualizzatore Storie, profili (anche aperti da Home/Esplora), post singoli, notifiche.
- Riconoscimento delle schermate tramite view ID di Instagram (indipendente dalla lingua) con fallback IT/EN.
- Niente redirect forzato ai DM all'apertura; app id `com.santaera.feedlock`, convive con l'originale.
- Nessun permesso INTERNET.

**Debug**: le build debug scrivono l'albero della schermata nel log a ogni cambio di schermata:
`adb logcat -s FeedLock`. Se Instagram cambia i view ID, si correggono le liste in cima a `FeedLockService.kt`.

---

# FeedLock

![Demo](demo.gif)

Take back control of how you use Instagram. Text your friends and stay connected without accidentally scrolling.

FeedLock is an Android accessibility service app that blocks the parts of Instagram designed to keep you scrolling — the feed, reels, and explore — while keeping the parts that actually matter fully intact.

| Accessible ✔️ | Blocked ❌ | 
|---|---|
| DMs, Profiles | Home feed, Reels, Explore | 

## How it works

Enable FeedLock's accessibility service once during setup and you're done. No accounts. No internet connection. No configuration. The moment Instagram opens, FeedLock is already working.

## Screenshots

| Onboarding | Blocked | 
|---|---|
| ![Onboarding](onboarding.png) | ![Blocked](blocked.png) | 

## Installation

FeedLock is not on the Google Play Store. You'll need to sideload it.

1. Download the latest APK from the [Releases](../../releases) page
2. On your Android device, enable **Install from unknown sources** in your settings
3. Open the APK on your device and install it
4. Open FeedLock and follow the one-step setup

## Requirements

- Android 8.0 or higher
- Instagram installed

## A note on stories

Stories are not currently accessible through FeedLock. This is a known limitation.

My suggestion: Go on web view if you really do want to see people's stories.

## Privacy

FeedLock does not collect, store, or transmit any data. It has no internet access and never touches your Instagram content. The accessibility service is used solely to detect which screen is active within Instagram.

[Full Privacy Policy](PRIVACY.md)

## License

MIT — see [LICENSE](LICENSE) for details.
