# Facebook App Ads Remover

Telegram: [Facebook Ads Remover announcements](https://t.me/LoukiousFB)

An LSPosed/Xposed module for `com.facebook.katana` that removes ads using structural DexKit discovery plus guarded, version-specific fast paths.

Original port target: Facebook `576.0.0.42.73`; development/device testing also covers `580.0.0.51.74`, `587.0.0.39.55`, `588.x`/`589.x` and `591.1.0.61.56`. Module `1.29` (versionCode 30). Discovery is primarily structural rather than based on hardcoded obfuscated class names, but an individual hook can still need revision after a Facebook update. Older versions (571 and below) are no longer supported.

Version 1.29 fixes downloads that saved the picture or sound of another video, and adds **chats inside Facebook** with their own privacy, original-quality, voice message and view-once options, **Material You backgrounds** with a wider **Material You accent**, **Hide active status**, **Block data collection**, original-quality photo and video uploads, cleaned copied links, and Facebook's internal menu. For patched copies it adds a signature bypass and installing beside Meta's other apps. Existing settings are retained, while discovery caches refresh for the new module version.

## Features

Everything below is available from the module's settings app. The defaults shown here match the current app configuration.

1. **Ads**
   - **Block News Feed ads** *(ON by default)* — removes sponsored feed posts, multi-ad units and ad-channel requests, and the ads between the posts on a profile.
   - **Block Story ads** *(ON)* — blocks sponsored story buckets and story-player ad breaks.
   - **Block Reels ads** *(ON)* — blocks dedicated Reels/Shorts ads and banners.
   - **Block Marketplace ads** *(ON)* — removes sponsored tiles, boosted listings and Marketplace video ads.
   - **Block game ads** *(ON)* — rejects interstitial, rewarded and banner ad requests in Facebook games; rewarded requests still resolve successfully so supported games can grant the reward.
   - **Extra feed protection** *(ON)* — adds extra News Feed cache/render protection for sponsored content.

2. **Feed filters**
   - **Hide Threads posts** — removes Threads promotion stories from the feed.
   - **Hide Reels** — removes Reels/Shorts stories from the News Feed.
   - **Hide suggestions** — removes suggested/engagement stories.
   - **Hide People You May Know** — removes People You May Know feed units.
   - **Hide Stories in feed** — removes the Stories tray and its feed render.
   - **Hide AI-generated content** — filters stories Facebook marks as self-disclosed or Meta-detected AI content, in the feed and on profiles.
   - **Keyword filter** — hides feed stories whose text, shared posts, or photo descriptions (OCR/alt-text) contain any configured keyword, case-insensitively.
   - **Block auto-refresh** — blocks revisit, warm-start, foreground, forced and Back-button News Feed refreshes.
   - **Back leaves the feed** — Back on the News Feed leaves Facebook at once instead of scrolling to the top and refreshing.

3. **Stories**
   - **View stories without marking seen** — blocks Facebook's seen-reporting controller.
   - **Hide Stories tray** — keeps the Stories card out of the feed.

4. **Appearance**
   - **Force dark mode** — forces Facebook's dark theme.
   - **AMOLED black mode** — converts Facebook's dark neutral backgrounds to true black while preserving text, media and intentional colored surfaces.
   - **Turn off HDR** — keeps photos and videos at normal brightness where supported, reducing brightness jumps and preserving eye comfort mode.

     Video uses decoder tone mapping or an SDR surface brightness limit where Android supports it. If both are unavailable, playback continues and Diagnostics reports that HDR may remain active. Actual HDR suppression still needs testing on an HDR-capable phone.
   - **Material You accent** — buttons, links, highlights, switches, the selected tab and the Facebook logo take the system accent colour (Android 12+ dynamic colour) instead of Facebook blue or white.
   - **Material You backgrounds** — pages, cards and grey buttons get a tint of the system accent colour in the dark theme. With AMOLED black mode, pages and cards stay black and only buttons and input fields are tinted.

5. **Privacy**
   - **Allow screenshots & recording** — clears `FLAG_SECURE` from Facebook activities.
   - **Block capture detection** — disables Facebook's screenshot and screen-recording watchers.
   - **Hide active status** — others see you as offline while you still see who is active. The Messenger app reports its own status.
   - **Block data collection** — usage events, performance traces, crash reports, the advertising ID and ad attribution are neither collected nor sent.

6. **Navigation**
   - **Hide Reels tab** — removes only the Reels button from Facebook's tab bar.
   - **Hide Marketplace tab** — removes only the Marketplace tab button.
   - **Hide Games tab** — removes only the Games/Gaming tab button.
   - **Log opened screens (for developers)** — logs activities Facebook starts, including action, URI and extras.

7. **Links**
   - **Open links in external browser** *(ON by default)* — opens outbound web links in your default browser; Facebook pages and login flows stay in the app.
   - **Remove link tracking** — opens the real destination instead of Facebook's redirect, without `fbclid`, `utm_…` and similar tags.
   - **Clean copied links** — copied links lose their tracking, and `facebook.com/share/…` links are replaced by the post's own address.

8. **Downloader & Repost**
   - **Download via browser** *(ON by default)* — hands media URLs to your browser instead of the built-in downloader.
   - **Show download buttons** *(ON)* — adds media-bound download/save actions for the Reel or Story currently open.
   - **Show repost buttons** *(OFF)* — adds native **Repost** actions to Reels and the Story three-dot menu to repost videos to a Facebook Page you manage.
   - **Quick download from copied link** — copying a Facebook link opens the quality-fetch / quick-download flow. Other links are never fetched, and the Facebook session is only sent to facebook.com over HTTPS.

9. **Video**
   - **Resume video position** — optionally restores the last saved playback position when reopening a video; manual seeking always takes priority.
   - **Background playback** — keeps the tracked video playing while Facebook is backgrounded, without a floating window.
   - **Video speed** — starts every new video at the chosen playback speed (`Off`, `1.25×`–`3×`) while preserving manual speed changes in Facebook's own menu.

10. **Messenger**
    - **Built-in Messenger** — opens chats inside Facebook even when the Messenger app is installed.
    - For chats inside Facebook only, all off by default:
      - **Hide typing**, **Hide "seen" in encrypted chats** (regular chats still show it) and **Hide Instants views**.
      - **Send original photos** and **Send original videos** — without shrinking them, up to 25 MB and 100 MB. Their location is removed.
      - **Better voice messages** — recorded in high quality, without noise removal and volume control.
      - **Save voice messages** — adds **Save audio** when you hold a voice message.
      - **Reopen view-once photos** — as often as you like, while Facebook still has them. Videos open in a small player of the module, because Facebook itself can't open them. The sender isn't told that you opened them.

11. **Uploads**
    - **Original photos** — uploads JPEG, PNG and WebP photos without shrinking them.
    - **Original videos** — uploads MP4 and MOV videos without converting them.

12. **Account**
    - **Export session** — exports Facebook's authentication and login-session files.
    - **Import latest** — restores the newest exported session.
    - **Import from file** — restores a session backup selected from storage.

13. **Internal menu**
    - **Open internal menu** — opens the settings that Facebook's own developers use. Facebook downloads them the first time; no root needed.

14. **Patched Facebook** (without root)
    - **Signature bypass** *(ON by default)* — shows a re-signed Facebook its original signature.
    - **Install beside Messenger and Instagram** — prepares an APK that can be patched and installed next to Meta's other apps.

15. **Module**
    - **Show launcher icon** — show or hide the module's launcher icon without disabling the module itself.

Unless marked **ON by default**, switches are **OFF by default**.

## Support development

If you find the module useful and want to support continued development:

**[Buy me a coffee ☕](https://buymeacoffee.com/loukious)**

## Feature details

The settings screen is the source of truth for user-facing controls. `ui/Toggles.kt` defines their display order, defaults and hook-level descriptions. The sections below document implementation details and edge cases.

### Ads

The ad-surface switches are independent, including their direct DexKit hooks. Some generic video/ad-break methods are used by both Stories and Reels, and the generic banner class scan has no reliable UI context: those shared methods block only when **all** affected surface switches are on, rather than silently blocking a disabled surface. Facebook's global ad-free-session status spoof also runs only when all five ad-family switches (News Feed, Stories, Reels, Marketplace and Games) are enabled. Consequently, Story ads alone may not suppress every sponsored circle in the Stories tray: those previously relied on the global spoof. On upgrade, the retired `ads.enabled` master setting is migrated to the new switches once; the former Reels shopping-card toggle and dedicated hook are removed.

### Feed filters

#### Shared feed-filtering engine

`hooks/FeedFilterEngine.kt` owns the reusable `FeedItemSignals` / `FeedFilterRule` / `FeedFilterEngine` contracts and keep/remove partition logic; `FeedContentRules.kt` owns the per-toggle rule set. A new feed-content rule is defined once and can run wherever a Facebook adapter supplies its signals. `AiTransparencyInspector.kt` provides one bounded, reflection-cached TreeJNI classifier shared by all data-layer adapters. The engine reads a single setting snapshot per list/render and fails open on unknown objects or unsupported reflection shapes.

`NewsfeedFilterHook` adapts the classic `processNewStories` collection. `FeedGuardHook` adapts CSR cache input and output, late cached lists, and the Litho feed-component render hook. These four paths use the **same rule decisions**, while preserving their own Facebook-specific discovery and collection reconstruction. Other independent ad-provider, game and banner hooks are not replaced by this feed-only engine.

A profile loads its posts separately, so none of those paths see them. `ProfilePostsHook` hooks the component that draws each post there and applies the rules for ads and AI content; the other filters are left out, because a profile is opened on purpose. An ad is recognized the way Facebook does it: its `sponsored_data` has an `impression_logging_url`.

On Facebook 580, AI pre-render classification resolves the row's primary `GraphQLStory` through the `GraphQLFeedUnitEdge.node` virtual-model hash (`0x0033ae02`, avoiding the side-effectful `inflateFeedUnit` method) and tests the affirmative detected/self-disclosed metadata children. The plugin's `gen_ai_transparency_label_info` field (`0x39dd8998`) is **not** sufficient for filtering: many ordinary stories have this subtree, including a default `AI content` title. An initial experimental presence/title classifier removed nearly the whole CSR batch and was rolled back. Only affirmative AI Boolean metadata removes a post at the data/render layers; unknown story shapes fail open. On-device after the correction, both `pipeline=LITHO_RENDER removed=1 rule=AI_CONTENT` and `pipeline=CLASSIC ... rules={AI_CONTENT=1}` were observed, with the UI fallback reporting no hide on those passes. The CSR adapter also continues removing ordinary sponsored and Reels entries; not every AI-labeled post necessarily exposes the metadata on every path.

The AI-label UI fallback remains supplemental: Facebook/Litho exposes its displayed badge through virtual accessibility nodes, not ordinary Android `View` children. The bounded post-mount provider traversal previously logged `virtualMatches=1` and `UI fallback hid AI-content feed row`, and an after-filter UI XML dump no longer contained that label. Do not build accessibility-node trees during Litho mount/layout. Where the affirmative GraphQL signal exists, the upstream classifier now blocks the row before this fallback is needed.

Runtime rule counters use `FBAR.Filter` with `pipeline=CLASSIC`, `CSR_CACHE`, `LATE_CACHE` or `LITHO_RENDER`, and include `aiEvaluated`, removed totals and matched rule IDs. The cache adapters protect only paths whose hooks *actually installed*; a `FeedGuard: cached install: 0 hook(s)` line means those cached-path hooks are **not active**. This refactor intentionally uses a new `feed.guard.classes.rule-engine-v2` discovery key to trigger one new DexKit pass instead of trusting the older sponsored-only class cache on Facebook 580. Re-check installed hook counts after each Facebook update.

**Update resilience (FB 580 baseline):** `FeedHookSignatures` resolves CSR and late-cache methods from bounded argument-role combinations rather than obfuscated method names or fixed `ImmutableList` positions. Known 3-/4-argument signatures take precedence; unique alternatives up to seven arguments are supported. `FeedLithoSignatures` requires the component and wrapper to share one plausible context argument and supports bounded 1–6-argument render methods, including a shifted context parameter. Ambiguous candidate sets fail open rather than risking unrelated hook methods. These resolvers do not make arbitrary Facebook schema changes automatically compatible.

The shared `MethodCache` now validates Facebook version, module version and an explicit discovery schema, and rejects a snapshot if any cached method no longer resolves. A full discovery snapshot clears obsolete class entries. FeedGuard re-resolves every cached class's method *shape* and verifies CSR/late/Litho role counts; a stale or partial installation invalidates its sentinel and triggers a clean discovery on the **next** Facebook process, retaining whatever succeeded in the current process. A transient discovery exception is marked for retry, never recorded as a permanent `absent` result. Log `FBAR.Filter health stage=cache-install|full-scan|20s|90s` reports `NO_HOOK`, `HOOK_INSTALLED_NOT_INVOKED`, `INVOKED_NO_ITEMS`, `INVOKED_NO_REMOVALS` or `REMOVING`, plus separate installed/invoked/inspected/AI/removal counts. An installed hook alone is not evidence that it processes feed items.

### Stories

View stories without marking them seen; keep the Stories tray out of the feed.

### Appearance

Force dark mode; optional **AMOLED black mode** ports Morphe's true-black theme logic, turning Facebook's dark neutral background palette into pure black while leaving dividers, text, colored surfaces, images and light mode alone.

### Privacy

Allow screenshots and recording; block Facebook's own capture detection.

**Hide active status** (`hooks/ActiveStatusHook.kt`) changes only what is sent: presence requests say "offline", the MQTT connection is announced as unavailable, and Facebook's Active Status setting reads as off inside the methods that report it. What you receive is untouched. If one of the senders can't be found in a Facebook version, Active Status is treated as off altogether, which hides both directions.

**Block data collection** (`hooks/TelemetryHook.kt`) refuses events where they are created and also blocks every uploader: the Java one, the native Falco and XAnalytics loggers, and the addresses used for crash reports. It also runs in Facebook's background processes, which otherwise get no hooks. Performance markers are left alone, because some features wait for them.

### Navigation

Hide selected tab-bar entries without removing their destinations, or enable the activity-list logger to dump hidden activities Facebook starts.

### Links

**Open links in external browser** replaces launches to Facebook's normal in-app browser activities before they open. It uses the default browser, or offers a browser picker when no default is set. Facebook link shims are unwrapped; Facebook, Messenger and Meta pages retain their in-app flows. If no browser is available, Facebook handles the link as usual. The switch defaults ON; explicitly saved preferences are preserved.

**Remove link tracking** and **Clean copied links** share `hooks/LinkCleaner.kt`. It unwraps Facebook's link shims and removes known tracking parameters; names such as `ref` are only treated as tracking on Meta's own sites. A share link is made for one share and identifies it, so its redirect is looked up (without your login, and only on Facebook) and the post's address replaces it on the clipboard, unless something else was copied in between. Without a connection the share link stays, without its parameters.

### Messenger

One class of Facebook decides whether chats open in the app itself or in Messenger. It already picks the built-in Messenger when the Messenger app isn't installed; `hooks/BuiltInMessengerHook.kt` makes it always do so.

The chats share most of their code with the Messenger app, so these features come from [Messenger Plus](https://github.com/Loukious/MessengerPlus). `hooks/ChatMediaHook.kt` returns a copy of the original from the class that would shrink a photo or video, and raises the voice recorder's settings. `hooks/ChatVoiceSaveHook.kt` lets Facebook's own audio fetcher supply the file. Two things only exist in native code, which `src/main/cpp` searches for by its structure: encrypted chats are marked as read with `read-self`, the type Facebook uses when read receipts are off, and the voice encoder is switched to its audio mode. "Seen" in regular chats has at least five independent senders in Facebook and isn't hidden.

### Uploads

Facebook's uploader keeps an ordered list of ways to send a file. "Raw" is on that list for every file that wasn't edited, but last. `hooks/RawUploadHook.kt` moves it to the front, so if the server refuses an original, Facebook continues with its own conversion. An older photo uploader shrinks photos in a separate class; its result is replaced with the original. The location stored in a file is blanked in a copy first (`hooks/OriginalUpload.kt`). Edited, cropped, HEIC and AVIF files are left to Facebook. Facebook's servers still make their own copies for viewers.

### Internal menu

The code of the menu is an optional module (`internsettings`) that Facebook only downloads for its developers. `hooks/InternalMenu.kt` opens Facebook's own download screen for it, which continues to the menu. The menu closes itself for accounts that don't belong to an employee; the hook refuses that until the screen is in front, so Back still closes it. The account isn't disguised as an employee's, so entries that need Facebook's servers can still fail.

One of those is **MobileConfig**. Facebook's server only sends the names of its settings to employees, and settings that have no name in the APK would all share one blank entry. `hooks/MobileConfigNames.kt` writes the names file that the screen looks for. About 200 settings get their real name, because Instagram uses the same number for them (from the lists published by [piko](https://github.com/crimera/piko/tree/dev/docs/mappings)). The others are called by their number, about half of them with a hint in brackets, such as `_11888 (media gallery menu helper)`. A hint is **not** Meta's name: it's the class that reads the setting, or a text next to it in the code. `scripts/mobileconfig_names.py` generates both for a new Facebook version.

### Patched Facebook

Meta's apps all declare the same two permissions, which Android refuses when their signatures differ. **Install beside Messenger and Instagram** saves a copy of an original Facebook APK (`base.apk` of a bundle) with those names changed (`core/ApkPermissions.kt`); patch that copy. The module uses the new names in the running app (`hooks/SharedPermissionNames.kt`). The copy keeps Meta's signature block, from which the patchers read the original certificate. Such a Facebook can't share a login with Meta's other apps.

LSPatch and NPatch have a signature bypass of their own: leave it on. `hooks/SignatureBypass.kt` only acts when Facebook still sees a foreign signature, and never in an original Facebook.

### Downloader

Contextual download actions target the Reel or Story you are actually viewing, with the quality picker bound to that media ID; **Copy URL** copies only the currently selected quality; media can be handed to the browser instead of the in-module downloader; copied links can trigger quick-download. Reels get native **Download** and **Repost** sidebar buttons, and Stories get **Repost** in the three-dot menu. Repost reuses the existing Facebook Page posting flow (the page list comes from `graph.facebook.com`, the token from the live session).

The reel button is built with Facebook's own sidebar factory. Discovery fingerprints the sidebar's name and call structure rather than obfuscated class names; the factory signature validator accepts the known argument layouts (including the two objects Facebook 591 inserts after the icon) plus additional trailing boolean feature flags, preserving their live values from the reel being rendered. A changed meaning/order of the existing arguments fails closed with a log instead of calling the wrong factory. Reel discovery failures are retried after 72 hours (or immediately on a hook-schema or Facebook version change), and a failed cached hook is invalidated for rediscovery at the next Facebook start. See `ReelFactorySignatureTest` for 578/580/587/591 and forward-compatibility cases.

### Video

Optional video resume (**OFF by default**) restores a saved position once when reopening a video; short Reels get an earlier restore decision. Facebook's pooled player can seek automatically during Reel transitions, so the hook separates automatic positioning from genuine user scrubbing and includes a visit-level guard against repeated restore loops. Background playback is separate and keeps the tracked player active without a floating window.

### Account and Module

Account capture reads token and user ID together from Facebook's current authentication store. Startup clears unverified captured values; confirmed logout clears credentials, and token/cookie access rechecks the current session rather than trusting old callbacks or saved preferences.

Startup capture was observed on Facebook 587 on device. Account switching, token refresh, logout and store replacement have regression-test coverage, but those transitions have not been verified on device; the new authentication-store integration has not been verified against older Facebook APKs. Session export/import and launcher-icon visibility are described below.

## Settings App

The module ships its own Android app with a home/status screen, separate settings pages, Diagnostics and About. Open it from the launcher icon, or from the Xposed/Vector module list (Modules → Facebook App Ads Remover → settings).

The settings Activity uses Jetpack Compose and Material 3 Expressive with Android 12+ **Dynamic Color** (wallpaper-derived system palette). It follows the active light/dark scheme; older devices use a built-in color fallback. This applies only to the module settings Activity, not Facebook's own theme or the AMOLED hook.

**How a toggle reaches a hook.** Feature switches live in the framework's remote-preferences group `fbar_settings` (the LSPosed/Vector daemon database), which the module app writes through the libxposed *service* library and the hooks read inside the Facebook process through `XposedInterface.getRemotePreferences`. Plain `SharedPreferences` files in either app's storage are **not** part of that channel — the daemon never reads them. Until the service binds, feature switches render with their defaults and stay disabled. Several hooks read their toggle once at install, so changes require a Facebook restart.

**Applying changes.** Facebook compares its loaded settings with the saved ones whenever one of its screens opens. If they differ, it asks to restart; **Later** keeps it quiet until the settings change again. Undoing a change, or restarting Facebook yourself, needs no confirmation.

Earlier settings builds wrote to local storage in the module app; those values migrate when the service binds if the remote group is empty. Hooks also retain the Facebook-process-local `fbar_prefs` fallback until the remote group has values.

### Diagnostics

Open Facebook before requesting a report. **Save report** and **Share report** collect sanitized configuration and hook-discovery diagnostics, excluding raw activity and media payloads. Pending requests and private cached reports survive settings recreation, including while the system save picker is open.

### Session export / import

The **Account** section holds buttons rather than switches. *Export session* copies Facebook's live authentication/login-session files, including per-account login files and the signed-in-account registry, to `Download/FacebookAppAdsRemover` as `FBAR-Session-*.json`; separately captured tokens and cookies are not added. *Import latest* restores the newest export; *Import from file…* lets you browse to any of those JSON files, for instance one copied from another device. After a successful import Facebook closes; open it again to use the restored session. Backups contain login credentials and should be kept private.

The buttons send signature-protected broadcasts into the Facebook process, where `core.SessionBackup` accesses the session files.

### Hiding the launcher icon

The **Module** section's `Show launcher icon` switch takes the app out of the launcher. It is the odd one out on the screen: its value lives in `PackageManager`'s component state rather than the framework's remote preferences, so it needs no service and is enabled immediately. Hiding sits behind a confirmation dialog, because the icon is the normal way in.

The drawer entry is an `<activity-alias>` (`ui.LauncherAlias`), not the activity itself, so hiding the icon disables only that component. `ui.MainActivity` stays exported and startable by explicit intent, which is the way back:

```powershell
adb shell am start -n tn.loukious.facebookappadsremover/.ui.MainActivity
```

The manifest also carries an always-enabled second alias, `ui.InfoAlias`, with `ACTION_MAIN` + `CATEGORY_INFO`. `PackageManager.getLaunchIntentForPackage()` resolves `CATEGORY_INFO` before `CATEGORY_LAUNCHER`, and the Xposed module list opens a module's settings through exactly that call — without the second alias, hiding the icon would take the manager's settings button with it.

Two consequences worth knowing:

- Pixel Launcher's **search** does surface the `CATEGORY_INFO` entry (the app drawer does not — it queries `CATEGORY_LAUNCHER` explicitly). A search hit renders as package information, so tapping it opens *App Info* rather than this screen. App Info's own *Open* button does land on the settings screen.
- Hiding the icon cannot affect the module itself. The framework daemon loads the module from the APK path in its own database, so the hooks inside Facebook are untouched.

## Main Findings

- Obfuscated names such as `AiD`, `A84`, `A8t`, `ADF`, or `Aue` are too unstable to hardcode. They changed across builds and caused broken hooks.
- Stable strings and structural signatures are much more reliable than direct obfuscated names.
- Feed ads are inserted at multiple layers. Blocking only one layer is not enough.
- The main News Feed request is a mixed GraphQL payload containing organic and sponsored units. Blocking its host or request would also block the organic feed.
- The earliest safe client boundary found so far is the dedicated story-ad store layer identified by `AdsPaginatingNetworkAdBucketFetcher`, `FbStoryAdInDiscStoreImpl`, `IN_DISC_METADATA_KEY`, and `AD_BUCKETS_KEY`. The module blocks fetch, merge, deferred-update, and insertion methods there before ad units enter feed pools. The telemetry labels `ads_deletion`/`ads_insertion` are deliberately NOT used as class selectors anymore: unrelated story viewer classes log those labels, and hooking them blanks the story viewer (576's `X.BAl` was the story viewer's own `onDataChanged` handler).
- Game ads are not a single pipeline either. Quicksilver request hooks, postMessage hooks, and UI activity fallbacks all matter.
- Blocking `AudienceNetworkActivity` at `startActivity(...)` was too early and caused game hangs. Letting it launch and closing it immediately from activity lifecycle hooks worked better.
- `com.facebook.soloader.SoLoader` is not an ad class, but it *names* ad libraries. It holds the merged-native-library dispatch table, which lists every native library in the app — including ad-related ones such as `libmailboxinthreadadcontextbannerjni.so` — so a DexKit string-anchor scan for an ad-library name matches it. Sweeping it is fatal: its `loadLibrary` / `loadLibraryUnsafe` overloads return boolean, so a false-returning hook replaces them, no merged library ever gets its `JNI_OnLoad`, every `initHybrid` throws `UnsatisfiedLinkError`, and Facebook cannot start at all. Loader infrastructure must never be an anchor target — see the guard under Cache Invalidation.

## Hook Strategy

### Feed / Stories / Reels

- Resolve classes with DexKit using stable strings and method shapes.
- Resolve every matching story-ad provider instead of assuming one provider class; Facebook may split this pipeline between releases.
- Install feed, Reels, and game hooks independently so a changed Reels target cannot prevent feed-source filtering from loading.
- Remove ad-backed stories from the upstream list builder append path.
- Sanitize feed CSR filter inputs and outputs.
- Sanitize late-stage feed lists before they reach rendering.
- Block sponsored entries from the sponsored pool and story pool.
- Block story ad providers by intercepting merge/fetch/update style methods.
- Keep marker-based view removal as a last-resort safety net, not the primary News Feed path.

#### Facebook 576 Findings

- The feed component pair (576: wrapper `X.2q8`, component `X.2q4`) is discovered by Litho component name, not by obfuscated class name. Litho generated components pass a stable spec name to their base class constructor — `"NewsFeedFeedUnitComponent"` for the feed unit component and `"LoggingComponent"` for the generic wrapper Litho renders feed units through — and those strings survive Facebook's obfuscator. The class-load notifier reads the name reflectively (the generated base stores it in a final String field filled by a String constructor; the class is instantiated through its no-arg constructor to read it), and the full DexKit pass finds the same classes with an exact `usingStrings` match as a backstop.
- The cached initial News Feed (including a sponsored slot) assembles and renders within ~2s of a cold start — before any DexKit scan can finish. To win that race, the discovered guard pair is persisted in the host's `cacheDir` keyed by the Facebook version, and later launches load it right after `Application.attach`. The cached class names still fail `Class.forName` at attach time (the secondary dex is not configured yet), so every timed guard attempt re-tries registering them; the guard then installs ~200ms after attach, before the cached feed renders. This is what removes the "second feed item is a sponsored post" on force-close/reopen. A Facebook update changes the version key and falls back to the DexKit discovery, which then rewrites the cache.
- The wrapper renders via `A1F` only (no `A1H`), so the guard matches Litho layout entry points by shape — instance methods taking the Litho context (`X.3Qp`) with a non-primitive return — instead of requiring a method literally named `A1H`. Static builder factories with the same shape are excluded.
- The edge and wrapper-child fields are resolved structurally: the component's edge field is the one whose type is (or implements) the feed-item contract exposing `GraphQLFeedStoryCategory` (576: `X.3yV` via `B9B()`); the wrapper's child field is the one assignable to the component class.
- `StoryAdsInDisc` no longer exists anywhere in 576, and the story ad store moved to `X.BEC`. See the selector change above.
- The feed-item contract hooks (`X.3YX`/`X.3Xk` on 576) and the CSR/network/pool hooks all resolve structurally via DexKit (`X.21r` CSR filters, `X.21e` sponsored pool, `X.BEC` story ad store, late feed list hooks). The hardcoded 571 contract-class hints (`X.3YX`/`X.3Xk`), the Audience Network listener names (`X.mGv`/`X.mGo`), the Quicksilver handler name (`X.edO`), and the `X.2Jy` feed-object hint were removed entirely — the inspector and edge-field resolution work structurally (GraphQL edge class name, `GraphQLFeedUnitEdge`/`GraphQL`+`Feed` name matching, feed-story-category enum constants), and the AN reward no longer depends on them since the webview-delivery rewrite delivers the reward.
- The 571 hardcoded fast paths (`X.21p.Ani`, `X.1fM.A0B`, `X.21O.A03`, `X.2mm.A3F`, `X.1vr.addNewEdgeToCollection`, the `X.9xH`-style curated story-ad class list) were removed: they were all dead on 576, and the curated list even matched a network-connectivity helper (`X.9xH`) whose shape coincidentally fit the deferred-update rule. The seeded component guard seeds (`X.2q4`/`X.2q8`) were removed with the Litho-name discovery above.
- The global `addView` safety-net hook must never call `View.createAccessibilityNodeInfo()` on freshly added views. On 576, building the accessibility node mid-mount runs Facebook's custom-view accessibility code with side effects, and page-profile header text ("Sign up", "Followers", "posts") ends up blank after pull-to-refresh. `collectViewMarkerTexts` therefore reads only `contentDescription` and `text`.

### Native / Network Boundary

Facebook 571 stores most application bytecode in 18 Superpack secondary dex files. The small libraries visible directly in the APK, including `libfbunwindstack.so`, are not the feed-ad source. Networking may ultimately use native transports, but host-level blocking is too coarse because feed ads share the normal GraphQL request.

The preferred interception point is therefore after GraphQL data has been decoded but before dedicated ad providers merge it into the feed. Native or KernelSU hooks should only be considered if runtime logs show that the `ads_deletion` / `ads_insertion` provider hooks no longer resolve or fire.

### Game Ads

- Resolve Quicksilver ad request methods by their stable JSON error strings.
- Hook the Quicksilver `postMessage(String, String)` bridge as a second request-layer fallback.
- The runtime delegate the game webview actually uses (576: `X.q10`) is NOT the DexKit-discovered service delegate (`X.gJA`); it is caught at registration by hooking `WebView.addJavascriptInterface`. It is a thin delegate with no promise-resolve helper on its class, so request payloads can only be snapshotted there, not resolved.
- The promise result is delivered back into the webview as `evaluateJavascript("e = new Event('message');e.data = {...};window.dispatchEvent(e);")`. The module rewrites that JSON in place: for rewarded requests (`getrewardedvideoasync`/`getrewardedinterstitialasync`, and `showadasync` with a rewarded ad instance) error fields are dropped and `success/completed/didComplete/watched/rewarded` + `completionGesture:"post"` are forced, so the game grants the reward with no ad shown. The rewrite also covers `loadUrl` and `postWebMessage` deliveries. Note the envelope `type` stays `"rejectpromise"` on the rewritten `showadasync` responses — the game reads the outcome fields in `data`, and converting the envelope is unnecessary.
- Close `AudienceNetworkActivity`, `AudienceNetworkRemoteActivity`, and `NekoPlayableAdActivity` from lifecycle hooks as UI-level fallbacks.
- Only hard-block the playable activity launch path directly; Audience Network activity launches are allowed so their internal close/error flow can run before the activity is closed.

### Cache Invalidation

Two discovery results are persisted **inside the Facebook process**, and both are keyed against the build that produced them:

| Cache | File | Key | Rebuilt when |
|---|---|---|---|
| Method / discovery | `fbar_discovery_cache` in the host `cacheDir` | Facebook `versionCode` | the host version changes |
| Banner classes | `fbar_prefs_banner` in the host `shared_prefs` | Facebook `versionCode` **and** module `VERSION_CODE` | either stamp moves |

- **Why the banner cache needs the module stamp as well.** Its entries are obfuscated member names, so they mean something only for the exact host build — that is the host stamp. But the *scan's own semantics* change with the module, and that is precisely how a poisoned class set (the SoLoader entry) reached a shipped cache and stayed there: the list was written once and afterwards only ever read, so nothing could revise it. Stamping both makes the module version part of the cache's validity.
- **A stale cache is rebuilt only when a DexKit bridge is available.** On the discovery-cache-hit launch path there is none (`ModuleMain` passes a null bridge there), so a stale set is swept as it stands and the stamps are deliberately left stale: a name that no longer exists simply fails `Class.forName` and is skipped, and the loader guard makes a poisoned entry harmless. Wiping the set there would strand banner coverage until Facebook's data was cleared — deferring moves the rebuild to the next launch that does have a bridge.
- **The class set is filtered twice**: once at scan time, so a poisoned name is never written to the cache in the first place, and once before the sweep, so a cache written by an older module is harmless anyway. The sweep also never replaces `loadLibrary` / `loadLibraryUnsafe`, whichever class it lands on.

## Notes About Logs

- Runtime logs go through `core/L.kt`, which writes to logcat and to the framework's module log.
- Read them with `adb logcat -s FacebookAppAdsRemover FBAR.Discovery`; every hook has its own `FBAR.*` tag.
- Captured media URLs are logged only in debug builds, and Clean URL never logs the links it rewrites. Everything else is **not** gated behind `BuildConfig.DEBUG`: release builds are as loud as debug ones. Gating it is an open item.

## LSPatch (rootless) & Facebook clones

- **Cloned Facebook packages** (e.g. App Cloner or renamed packages) are supported without `staticScope` lock-in: enable the module for your clone package in LSPosed/Vector or patch it with LSPatch. Hooks detect `FacebookApplication` structurally instead of requiring the exact `com.facebook.katana` package name.
- **JingMatrix LSPatch (Manager mode):** opening the module's Settings app automatically asks LSPatch Manager (`org.lsposed.lspatch.action.REQUEST_PUSH`) to push its remote-preferences service, so settings work without Shizuku.
- **In-Facebook shortcut (all modes, including LSPatch Embedded):** **long-press the Facebook logo** at the top of the News Feed to open **Ads Remover** settings directly from inside Facebook — on rooted setups and LSPatch Manager mode it opens the standalone settings app, and in LSPatch Embedded mode (without the Manager app) it opens the built-in settings dialog (backed by the embedded remote store or host-local `fbar_prefs`).

## Build

- Android app module: `app`
- Host package: `com.facebook.katana`
- Application ID: `tn.loukious.facebookappadsremover`

Build the debug APK with:

```powershell
./gradlew :app:assembleDebug
```

`versionCode` / `versionName` live in `app/build.gradle.kts`; the output lands in `app/build/outputs/apk/debug/FacebookAppAdsRemover-v<versionName>-debug.apk`.

Releases are built, signed and published by `.github/workflows/release.yml` when a tag equal to `versionName` is pushed. Started by hand, it only builds the signed APK and attaches it to the run.

## Current Direction

- Prefer stable strings, type signatures, and runtime structure over obfuscated identifiers.
- Gate the remaining runtime logging behind `BuildConfig.DEBUG` (open item — only media URLs are gated today).
- Treat feed, story, and game ads as separate pipelines with separate fallbacks.
