# SecureChat UI/UX Audit & Design System (`DESIGN.md`)

> **Platform:** Android (Kotlin, Jetpack Compose, Material 3, `minSdk = 29`, `targetSdk = 36`)
> **Scope:** UI and UI-state improvements only. Firestore schema, auth flow, and package name (`com.securechat.app`) remain unchanged.
> **Precedence:** Official Android guidance and Material 3 win wherever guidelines conflict.

---

## 1. Comprehensive UI/UX Audit

### 1.1 Theme, Foundation & Resources
- **Incomplete Typography (`Type.kt`)**: Only `bodyLarge` is defined; the remaining 14 Material 3 type roles fall back to defaults while screens hardcode ad-hoc `fontSize`, `lineHeight`, and `letterSpacing` (`17.sp`, `15.sp`, `10.sp`, `FontWeight.ExtraBold`).
- **Contrast & Color Token Violations (`Color.kt`, `Theme.kt`)**:
  - `PrimaryBlue` (`#3B82F6`) with `Color.White` yields **3.68:1** — fails WCAG 2.1 AA (4.5:1) for normal/small text (outgoing message text, timestamps, unread count badges, and blue links).
  - `LightColorScheme.onSurfaceVariant` uses `Slate500` (`#64748B`), which drops to **4.34:1** on `Slate100` (`#F1F5F9` `surfaceVariant`), failing AA for normal text.
  - Screens frequently bypass `MaterialTheme.colorScheme` with hardcoded `Color.White`, `Color.Black`, `Color.Red`, `Color.Gray`, `Color(0xFF22C55E)`, `Color(0xFF3B82F6)`, `Color(0xFFF1F5F9)`, `Slate400`, and `Slate500`.
  - `Slate400` (`#94A3B8`) on `#FFFFFF` yields **2.56:1** (used in search placeholders, section headers, empty-state subtitles, and unselected theme chips).
  - `#22C55E` on `#FFFFFF` yields **2.28:1** (used for `"ONLINE"` / `"Online"` status text).
  - `DarkColorScheme` uses `outline = DarkBorder (0x33000000)` (black at 20% alpha on dark `#0E1621`/`#17212B` surfaces, rendering dividers virtually invisible) and omits `primaryContainer`, `surfaceContainer*`, `outlineVariant`, and `error` tokens.
- **Unpersisted Theme & System Bar Sync (`Theme.kt`, `MainActivity.kt`)**: `ThemeSelection` (`LIGHT` / `DARK` / `AUTO`) lives in `remember { mutableStateOf(ThemeSelection.AUTO) }` and resets on every app launch. When the user overrides system theme, system bar icon legibility (`isAppearanceLightStatusBars` / `isAppearanceLightNavigationBars`) needs to sync with the active app theme.
- **Unlocalized Strings (`strings.xml`)**: Only `app_name` and `default_web_client_id` exist in `strings.xml`; all user-facing copy is hardcoded in composables.

---

### 1.2 Login Screen (`LoginScreen.kt`)
- **Cluttered & Non-Scrollable Layout**: Combines a blurred background circle (`blur(100.dp)`), heavy card shadow (`20.dp`), shadowed logo (`24.dp`), and fixed `48.dp` spacers without vertical scroll or width constraints. Clips or crowds at `200%` font scale and on small/landscape screens.
- **Theme Mismatch**: Google button reads `isSystemInDarkTheme()` directly instead of `MaterialTheme.colorScheme`, causing mismatched button surfaces when the user chooses Light/Dark manually in Settings.
- **Missing Loading & Error Feedback**: `MainActivity.kt` logs `ApiException` and ignores failed `signInWithCredential` completions; the UI shows neither a loading indicator during sign-in nor a retryable error message.
- **Non-Functional Legal Links & Copy Honesty**: `"Terms of Service"` and `"Privacy Policy"` are styled as blue links (`3.68:1` on white) with no click action or destination. Copy (`"Connect with friends securely..."`) should avoid implying cryptographic/end-to-end encryption guarantees the Firestore backend does not implement.

---

### 1.3 Chat List Screen (`ChatListScreen.kt`)
- **Empty-State Loading Flash & Missing Error State**: `chats` initializes to `emptyList()`, causing `"No chats yet"` to flash before Firestore delivers the first snapshot. `getChats()` / `searchUsers()` errors are logged and never surfaced to the user.
- **Readability & Typography**:
  - Recipient display names are forced `.uppercase()`, reducing word-shape recognition and altering user names.
  - Status labels use all-caps (`"ONLINE"`, `"INVISIBLE"`, `"OFFLINE"`) in low-contrast colors.
  - Timestamps (`formatTimestampShort`) emit `"now"`, `"5 minutes"`, `"3 hours"`, `"MMM d"` instead of concise `"5 min"` and `"Yesterday"`.
  - Unread badge hardcodes `fontSize = 10.sp` inside a fixed `20.dp` circle, which clips at `200%` font scale.
- **Visual Noise**: Unread row highlight (`primary.copy(alpha = 0.15f)`) fills edge-to-edge heavily rather than using a subtle container tint + clear unread indicator.
- **Lazy List Performance & Keys**:
  - `LazyColumn` omits `key` and `contentType` for both `chats` and `searchResults`.
  - Each `ChatListItem` triggers per-item `LaunchedEffect` Firestore listeners without stable list keys.
- **Edge-to-Edge & Touch Targets**:
  - `LazyColumn` passes hardcoded `PaddingValues(bottom = 32.dp)` while `Box` consumes `Scaffold` `innerPadding`, clipping scrollable content above the navigation bar instead of drawing behind it safely.
  - Search clear `IconButton` is `32.dp` (below the `48.dp` Android minimum touch target).
- **Honesty & Accessibility**:
  - `ChatListItem` line 501 sets `isOnline = otherUser?.status == "online"`, ignoring `otherUser?.showOnlineStatus` and rendering `DoneAll` ("delivered") solely because the other user is online.
  - Avatars and status ticks have `contentDescription = null`; rows lack merged semantic state descriptions (unread count, presence).

---

### 1.4 Chat Window Screen (`ChatWindowScreen.kt`)
- **Invisible "Seen" Ticks (Contrast Bug)**: Outgoing `MessageBubble` uses `color = MaterialTheme.colorScheme.primary` (`#3B82F6`) while the "seen" `DoneAll` icon uses `tint = Color(0xFF3B82F6)` — **1.00:1 contrast (completely invisible)**. Timestamp uses `onPrimary.copy(alpha = 0.6f)` on `#3B82F6` (~2.2:1).
- **Fake Delivery Ticks & Privacy Leak**: Line 472 (`val isDelivered = otherUserOnline`) displays `"delivered"` (`DoneAll`) whenever `otherUser?.status == "online"`, and line 300 passes `otherUser?.status == "online"` without checking `showOnlineStatus != false`.
- **Re-animation on Scroll**: `MessageBubble` creates `remember { MutableTransitionState(false).apply { targetState = true } }` per item, replaying `slideInVertically + fadeIn` whenever items scroll out of and back into the viewport.
- **Forced Auto-Scroll**: `LaunchedEffect(chatId)` calls `animateScrollToItem(it.size - 1)` on every `getMessages` emission, snapping the user to the bottom even while reading older history.
- **Missing Date Separators & Message Grouping**: All messages have uniform `16.dp` spacing with no day headers (`Today`, `Yesterday`, `MMM d`) and no grouped bubble spacing/corners for consecutive messages from the same sender.
- **Duplicate Send & Missing Sending/Failed States**: Tapping Send launches an unguarded coroutine and clears `text` only after `sendMessage` completes, allowing duplicate sends on rapid double-tap. `ChatRepository.sendMessage` swallows errors, leaving no `Sending` or `Failed` (tap-to-retry) UI state.
- **Broken IME Insets & System Back**:
  - `navigationBarsPadding().imePadding()` is attached only to the composer `Surface` inside `Scaffold.bottomBar`, leaving the emoji panel, image preview, and message list handling inconsistent when the keyboard opens.
  - System Back does not close `viewingImage` (fullscreen image overlay) or `showEmojiPicker`.
- **Dead Action Buttons**: Top app bar Audio Call (`Icons.Outlined.Call`) and Video Call (`Icons.Outlined.Videocam`) buttons have empty `onClick` lambdas.
- **Performance & Accessibility**:
  - `LazyColumn` `itemsIndexed(messages)` has no `key` or `contentType`.
  - `Modifier.chatBackgroundPattern` allocates/loops inside `drawBehind` on every draw pass instead of `drawWithCache`.
  - Emoji grid cells (`40.dp`) and image-preview close button (`20.dp`) are below the `48.dp` minimum touch target.
  - Fullscreen image viewer does not apply `safeDrawingPadding()` / `statusBarsPadding()` to its close button.
  - Message bubbles and image thumbnails lack descriptive TalkBack labels/semantics.

---

### 1.5 Settings Screen (`SettingsScreen.kt`)
- **Not Scrollable**: Uses a plain `Column` without `verticalScroll`, causing clipping on compact devices, landscape mode, and `200%` font scale.
- **Inconsistent Rows & Styling**: Appearance card, Privacy toggle card, and Log Out card use inconsistent spacing, hardcoded `Slate400`/`Slate500`/`Color.White`/`Color.Red`/`PrimaryBlue`, and deprecated `Icons.Default.Logout` (should be `Icons.AutoMirrored.Filled.Logout`).
- **Accessibility & Profile Fallback**:
  - `Switch` row is not wired as a full-row toggleable control with merged semantics.
  - `ThemeOption` unselected text/icons use `Slate400` (**2.56:1** on light surfaces).
  - Profile photo uses `currentUser?.photoUrl` without `getOptimizedGooglePhotoUrl`.
- **Missing Logout Confirmation**: Tapping `"Log Out"` logs out immediately without a confirmation dialog.

---

## 2. Visual Direction & Calm Blue Identity

SecureChat preserves its calm slate-and-blue identity while upgrading contrast, surface hierarchy, and restraint:
- **Light Mode**: Clean crisp white cards/bars (`#FFFFFF`) over a calm cool-slate canvas (`#F8FAFC`), anchored by accessible **Royal Blue (`#2563EB`)** for primary actions and outgoing message bubbles (**5.17:1** with white text), with deeper `#1D4ED8` for inline text links (**6.70:1** on white).
- **Dark Mode**: Restrained deep navy-slate canvas (`#0E1621`) and elevated chat surface (`#17212B` / `#1E2B38`) with desaturated **Sky Blue (`#60A5FA`)** for accents/links (**6.41:1** on `#17212B`) and deep blue container (`#1E3A8A`) with soft ice-blue text (`#EFF6FF`) for calm, low-glare outgoing bubbles.
- **Quiet Hierarchy**: Remove blurred glows, heavy drop shadows (`20–24.dp`), and forced all-caps; rely on subtle tonal surface steps (`surface` -> `surfaceContainerLow` -> `surfaceContainerHigh`), crisp `1.dp` hairline dividers (`outlineVariant`), and clear typography.

---

## 3. Color Roles (WCAG 2.1 Verified)

### 3.1 Light Color Scheme
| Material 3 / Semantic Role | Hex | Usage | Verified Contrast Pair |
|---|---|---|---|
| `primary` | `#2563EB` | Primary buttons, FAB, unread badges, outgoing bubble | `#FFFFFF` on `#2563EB` = **5.17:1** (AA) |
| `onPrimary` | `#FFFFFF` | Text & icons on `primary` | **5.17:1** |
| `primaryContainer` | `#DBEAFE` | Subtle unread highlight, active chips, icon wells | `#1E3A8A` on `#DBEAFE` = **8.49:1** (AAA) |
| `onPrimaryContainer` | `#1E3A8A` | Text/icons inside `primaryContainer`, inline links | **8.49:1** |
| `secondary` | `#475569` | Secondary accents | `#FFFFFF` on `#475569` = **7.58:1** |
| `onSecondary` | `#FFFFFF` | Content on `secondary` | **7.58:1** |
| `secondaryContainer` | `#E2E8F0` | Tonal buttons, secondary pills | `#1E293B` on `#E2E8F0` = **11.87:1** |
| `onSecondaryContainer` | `#1E293B` | Text/icons inside `secondaryContainer` | **11.87:1** |
| `tertiary` | `#1D4ED8` | Links, "typing..." accent, interactive blue text | `#1D4ED8` on `#FFFFFF` = **6.70:1** (AA+) |
| `background` | `#F8FAFC` | Screen canvas (Login, Chat window, Settings) | `#0F172A` on `#F8FAFC` = **17.06:1** |
| `onBackground` | `#0F172A` | Primary text on `background` | **17.06:1** |
| `surface` | `#FFFFFF` | Top bars, chat list canvas, incoming bubbles, cards | `#0F172A` on `#FFFFFF` = **17.85:1** |
| `onSurface` | `#0F172A` | Primary text on `surface` | **17.85:1** |
| `surfaceVariant` | `#F1F5F9` | Search pill, composer input, deleted bubbles | `#475569` on `#F1F5F9` = **6.92:1** (AA+) |
| `onSurfaceVariant` | `#475569` | Secondary text, timestamps, placeholders, icons | **7.58:1** on `#FFFFFF`, **6.92:1** on `#F1F5F9` |
| `surfaceContainerLowest` | `#FFFFFF` | Highest-contrast card surface | — |
| `surfaceContainerLow` | `#F8FAFC` | Grouped settings container / subtle card | — |
| `surfaceContainer` | `#F1F5F9` | Input fields, segmented control track | — |
| `surfaceContainerHigh` | `#E2E8F0` | Elevated tonal surface / pressed state | — |
| `outline` | `#64748B` | Interactive input borders, focusable outlines | `#64748B` on `#FFFFFF` = **4.76:1** (>= 3:1 UI) |
| `outlineVariant` | `#E2E8F0` | Subtle 1dp dividers, card borders | **1.25:1** (decorative only) |
| `error` | `#B91C1C` | Error text, failed send icon, logout icon | `#B91C1C` on `#FFFFFF` = **6.47:1** (AA+) |
| `onError` | `#FFFFFF` | Text on `error` | **6.47:1** |
| `errorContainer` | `#FEE2E2` | Error banners, destructive icon container | `#991B1B` on `#FEE2E2` = **6.80:1** |
| `onErrorContainer` | `#991B1B` | Text/icons inside `errorContainer` | **6.80:1** |

### 3.2 Dark Color Scheme
| Material 3 / Semantic Role | Hex | Usage | Verified Contrast Pair |
|---|---|---|---|
| `primary` | `#60A5FA` | Primary accents, active switches, links, FAB | `#081426` on `#60A5FA` = **7.26:1** (AAA) |
| `onPrimary` | `#081426` | Text & icons on `primary` | **7.26:1** |
| `primaryContainer` | `#1E3A5F` | Outgoing chat bubble, unread highlight, active icon well | `#DBEAFE` on `#1E3A5F` = **9.43:1** (AAA) |
| `onPrimaryContainer` | `#DBEAFE` | Outgoing message text, timestamps, badges in container | **9.43:1** |
| `secondary` | `#94A3B8` | Secondary icons/accents | `#94A3B8` on `#17212B` = **6.35:1** |
| `onSecondary` | `#0F172A` | Text on `secondary` | — |
| `secondaryContainer` | `#242F3D` | Tonal buttons, secondary pills | `#E2E8F0` on `#242F3D` = **10.97:1** |
| `onSecondaryContainer` | `#E2E8F0` | Text/icons on `secondaryContainer` | — |
| `tertiary` | `#93C5FD` | Subtle highlights, typing indicator | `#93C5FD` on `#17212B` = **9.0:1+** |
| `background` | `#0E1621` | Screen canvas (OLED-friendly near-black navy) | `#E2E8F0` on `#0E1621` = **14.74:1** |
| `onBackground` | `#E2E8F0` | Primary text on `background` | **14.74:1** |
| `surface` | `#17212B` | Top bars, incoming bubbles, cards, chat list | `#E2E8F0` on `#17212B` = **13.22:1** |
| `onSurface` | `#E2E8F0` | Primary text on `surface` | **13.22:1** |
| `surfaceVariant` | `#242F3D` | Search pill, composer input, deleted bubbles | `#A8B8CC` on `#242F3D` = **6.71:1** (AA+) |
| `onSurfaceVariant` | `#A8B8CC` | Secondary text, timestamps, placeholders, icons | **8.06:1** on `#17212B`, **6.71:1** on `#242F3D` |
| `surfaceContainerLowest` | `#0B111A` | Deepest recessed surface | — |
| `surfaceContainerLow` | `#131C27` | Grouped settings container | — |
| `surfaceContainer` | `#17212B` | Default card/sheet surface | — |
| `surfaceContainerHigh` | `#242F3D` | Elevated composer/modal surface | — |
| `outline` | `#64748B` | Interactive outlines | >= 3:1 against `#17212B` |
| `outlineVariant` | `#283546` | Subtle 1dp dividers, card borders | Subtle hairline on `#17212B` |
| `error` | `#FCA5A5` | Error text, failed message indicator, logout accent | `#FCA5A5` on `#17212B` = **8.58:1** |
| `onError` | `#450A0A` | Text on `error` | — |
| `errorContainer` | `#7F1D1D` | Error banner, destructive icon well | `#FEE2E2` on `#7F1D1D` = **8.20:1** |
| `onErrorContainer` | `#FEE2E2` | Text/icons inside `errorContainer` | **8.20:1** |

### 3.3 Extended Semantic Colors (`SecureChatColors` CompositionLocal)
Colors not covered by `MaterialTheme.colorScheme` (plus readable bubble meta/ticks):
- **Online Presence**: Light `#15803D` (**5.02:1** on `#FFFFFF`), Dark `#4ADE80` (**9.35:1** on `#17212B`). Always paired with text label (`"Online"` / `"Offline"` / `"Invisible"`) or semantic `contentDescription` — never color-only.
- **Offline / Invisible Dot**: `onSurfaceVariant` (`#475569` Light / `#A8B8CC` Dark).
- **Outgoing Bubble Surface & Content**:
  - Light: `primary` (`#2563EB`) / `onPrimary` (`#FFFFFF`, **5.17:1**), metadata at `0.88f` alpha (preserving >= 4.5:1), seen tick uses crisp `#FFFFFF` (with distinct `DoneAll` icon vs single `Done` for sent — never blue-on-blue!).
  - Dark: `primaryContainer` (`#1E3A5F`) / `onPrimaryContainer` (`#DBEAFE`, **9.43:1**), seen tick uses `primary` (`#60A5FA`) on `#1E3A5F` (high contrast + distinct `DoneAll` shape).

---

## 4. Typography Scale (Full Material 3)

Use Android system `FontFamily.Default` (Roboto) with `sp` units across all 15 Material 3 roles so font scaling up to **200%** works seamlessly without fixed-height clipping. Avoid `FontWeight.ExtraBold` and forced `.uppercase()` on user names.

| M3 Role | Size / Line Height | Weight | Letter Spacing | Primary Usage in SecureChat |
|---|---|---|---|---|
| `displayLarge` | 57sp / 64sp | Normal (400) | -0.25sp | M3 baseline |
| `displayMedium` | 45sp / 52sp | Normal (400) | 0sp | M3 baseline |
| `displaySmall` | 36sp / 44sp | Bold (700) | -0.5sp | Login app title (`"SecureChat"`) |
| `headlineLarge` | 32sp / 40sp | SemiBold (600) | 0sp | M3 baseline |
| `headlineMedium` | 28sp / 36sp | SemiBold (600) | 0sp | M3 baseline |
| `headlineSmall` | 24sp / 32sp | SemiBold (600) | 0sp | Settings profile name |
| `titleLarge` | 22sp / 28sp | SemiBold (600) | 0sp | Top bar screen titles, empty-state headline |
| `titleMedium` | 16sp / 24sp | SemiBold (600) | 0.15sp | Chat row name, chat header name, primary CTA label |
| `titleSmall` | 14sp / 20sp | Medium (500) | 0.1sp | Settings row titles, dialog titles |
| `bodyLarge` | 16sp / 24sp | Normal (400) | 0.25sp | Message bubble text, composer input |
| `bodyMedium` | 14sp / 20sp | Normal (400) | 0.25sp | Chat last-message preview, search input, settings subtitles |
| `bodySmall` | 12sp / 16sp | Normal (400) | 0.4sp | Email subtext, helper/error captions |
| `labelLarge` | 14sp / 20sp | Medium (500) | 0.1sp | Buttons, dialog actions, theme option labels |
| `labelMedium` | 12sp / 16sp | Medium (500) | 0.5sp | Section headers, date separator pills, typing/status labels |
| `labelSmall` | 11sp / 16sp | Medium (500) | 0.5sp | Timestamps, unread badge count (no `10.sp` overrides; pill expands cleanly at 200% scale) |

---

## 5. Spacing, Grid & Adaptive Layout Rules

- **4/8dp Baseline Rhythm**:
  - `4.dp`: Tight inline icon-to-text gaps, intra-group message spacing (`4.dp`).
  - `8.dp`: Minimum spacing between adjacent touch targets, avatar-to-bubble gap, action gaps.
  - `12.dp`: Group gap between different senders or message sections, vertical row padding.
  - `16.dp`: Standard screen horizontal gutter (Compact), list `contentPadding`, card internal padding.
  - `24.dp`: Section spacing, Medium/Expanded horizontal gutters (`24.dp`).
  - `32.dp`: Hero vertical rhythm (used only inside scrollable containers).
- **Touch Targets**: All interactive icons, clear buttons, emoji cells, image-remove buttons, and rows have a minimum `48.dp x 48.dp` hit target (`Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)` or `IconButton`).
- **Adaptive Breakpoints** (no `BoxWithConstraints` inside lazy items):
  - **Compact (`< 600.dp`)**: Full-width lists; message bubble max width `280.dp` (or `78%` screen width).
  - **Medium (`600.dp–840.dp`) & Expanded (`> 840.dp`)**: Constrain Login (`440.dp` max width), Settings (`560.dp` max width), and Chat List/Thread content (`720.dp` max width centered) so lines remain readable on tablets/foldables without letterboxing.
- **Edge-to-Edge & IME Insets**:
  - `MainActivity` keeps `enableEdgeToEdge()` and `android:windowSoftInputMode="adjustResize"`.
  - Pass `Scaffold`'s `innerPadding` directly into `LazyColumn(..., contentPadding = innerPadding)` (with `consumeWindowInsets(innerPadding)`) rather than clipping the list inside a padded parent `Box`.
  - Apply `imePadding()` + `navigationBarsPadding()` cleanly on the outer chat `Scaffold` / composer container without double-padding.
  - Fullscreen image dialog/overlay applies `safeDrawingPadding()` around its Close button.

---

## 6. Shapes & Elevation

- **Cards / Settings Groups**: `RoundedCornerShape(16.dp)` with subtle `surfaceContainerLow` fill and `1.dp` `outlineVariant` border (replacing heavy `20.dp` shadows).
- **Inputs (Search bar, Message composer)**: `RoundedCornerShape(24.dp)` pill, minimum height `48.dp`, expanding naturally with `200%` font scale.
- **Buttons**: `RoundedCornerShape(14.dp)` (`minHeight = 48.dp`, `defaultMinSize` + flexible vertical padding for wrapped text at 200%).
- **Message Bubbles**:
  - Standalone or end-of-group bubble: `18.dp` outer corners, `4.dp` tail corner on sender side.
  - Consecutive grouped bubbles from same sender: `18.dp` outer corners, `6.dp` stacked inner corners on the sender edge (`topEnd`/`bottomEnd` for self, `topStart`/`bottomStart` for other).
  - Deleted messages: tonal `surfaceVariant` with `0.dp` elevation and subtle `outlineVariant` border.
- **Date Separator Chips**: `RoundedCornerShape(12.dp)` (`surfaceContainerHigh`, `labelMedium`).

---

## 7. Shared Component Specifications (`ui/components/`)

1. **`UserAvatarWithPresence`**:
   - Circular `AsyncImage` using `getOptimizedGooglePhotoUrl`, graceful fallback initials/person icon on blank or failed photo load, optional presence badge dot (`online` in semantic green only when `showOnlineStatus != false`), and optional semantic label.
2. **`ChatListRow`**:
   - Stable `key = chat.id` and `contentType = "chat_row"`.
   - Displays mixed-case display name, concise timestamp (`"now"`, `"5 min"`, `"3 hr"`, `"Yesterday"`, `"MMM d"`), `"typing..."` or last-message preview with truthful status icon, subtle `primaryContainer` tint + bold title/timestamp + auto-sizing unread pill (`minSize = 20.dp`, expands with `sp`), and merged TalkBack semantics.
3. **`MessageBubble`**:
   - Supports grouped corner radii, inline image thumbnail (`clickable` with contentDescription) + caption, deleted message styling, sending (`Schedule` / subtle spinner) / sent (`Done`) / seen (`DoneAll`) / failed (`ErrorOutline` + `"Tap to retry"`) states, no scroll-triggered re-animation, and unified TalkBack description.
4. **`MessageComposer`**:
   - Single-source-of-truth attachment preview strip (with `48.dp` remove target), emoji toggle (`48.dp` target), image picker (`48.dp` target), multi-line `OutlinedTextField` (`maxLines = 4`), and guarded Send button (`isSending` prevents duplicate taps while in flight).
5. **`StateViews` (`LoadingState`, `EmptyState`, `ErrorState`)**:
   - Unified, centered, theme-token-driven components with optional retry CTA for loading/empty/error states across Login, Chat List, and Chat Window.

---

## 8. Phase 5 Honesty & Call-Button Decisions

1. **Call & Video Buttons in `ChatWindowScreen` (Action Needed Before Phase 5)**:
   Currently `Icons.Outlined.Call` and `Icons.Outlined.Videocam` have empty `onClick` handlers. Two clean options:
   - **Option A (Recommended if ZegoCloud calls are desired)**: Wire both buttons to ZegoCloud's `ZegoSendCallInvitationButton` (already packaged via `im.zego:zego_uikit_prebuilt_call_android:+` and initialized in `CallService.init(...)` inside `MainActivity.kt` with `userID` and `userName`), passing the target `ZegoUIKitUser(otherUserId, otherUserName)` and `isVideoCall = false / true`, plus runtime `CAMERA` / `RECORD_AUDIO` permission checks.
   - **Option B (Recommended if calls are out of scope for now)**: Hide/remove both buttons from the `TopAppBar` so the app never presents non-functional controls.
2. **Truthful Message Delivery Ticks & Privacy**:
   - Current Firestore `Message.status` only tracks `"sent"` and `"seen"` (neither Android nor web writes `"delivered"`).
   - Remove the fake `isDelivered = otherUserOnline` check: show single checkmark (`Done`) for `"sent"`, double checkmark (`DoneAll`) **only** when `status == "seen"`, clock/progress for local `"sending"`, and error icon + retry for local `"failed"`.
   - Always check `otherUser?.showOnlineStatus != false` before displaying `"Online"` or the green presence dot anywhere (including `ChatListItem` and `ChatWindowScreen`).
3. **Security / Legal Claims**:
   - Do not claim end-to-end encryption or show clickable-looking `"Terms of Service"` / `"Privacy Policy"` text without real destinations. Replace login subtitle with honest messaging copy (`"Fast, simple messaging with your contacts."`) and remove the dead legal footer unless real URLs are provided.
