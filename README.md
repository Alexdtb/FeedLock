# FeedLock

![Demo](demo.gif)

Take back control of how you use Instagram. Text your friends and stay connected without accidentally scrolling.

FeedLock is an Android accessibility service app that blocks the parts of Instagram designed to keep you scrolling — the feed, reels, and explore — while keeping the parts that actually matter fully intact.

| Accessible ✔️ | Blocked ❌ | 
|---|---|
| DMs, Stories, Profiles, Search | Home feed, Reels, Explore | 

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

Stories are available: the Home feed is covered, but the Stories tray above it stays visible and tappable.

FeedLock finds the tray through Instagram's internal view IDs, so a future Instagram update may require updating the ID lists at the top of `FeedLockService.kt`.

## Privacy

FeedLock does not collect, store, or transmit any data. It has no internet access and never touches your Instagram content. The accessibility service is used solely to detect which screen is active within Instagram.

[Full Privacy Policy](PRIVACY.md)

## License

MIT — see [LICENSE](LICENSE) for details.
