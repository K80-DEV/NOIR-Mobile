# Appearance

Open **Settings → Appearance** to configure NOIR's theme, motion, chat presentation, and font.

## Theme & Color

- **Neon** is the default color scheme, the same as on the NOIR website. NOIR's own themes set light or dark mode themselves. Choose another scheme to use Theme Mode.
- **Theme Mode** follows the device or forces light or dark mode.
- **AMOLED** uses a pure white background in light themes and pure black in dark themes. Cards and dialogs retain their color layers, while decorative background blobs and gradients are hidden. It is off by default, applies immediately, and is included in Settings backups. The **OLED** theme always uses it.
- **Dynamic Color** is available on Android 12 and newer. While it is enabled, NOIR uses the system palette and disables the manual color-scheme and scheme-style selectors. With a NOIR theme, only the accent colors come from the system. The theme keeps its own backgrounds and text.
- **Color Scheme** selects a NOIR palette, and **Scheme Style** adjusts how that palette is applied.

## Foldables and Tablets

**Settings → Foldables and tablets** has a switch for every feature below.

**Wide screens** are at least 700 dp wide, such as an unfolded phone, a flip turned sideways, or a tablet. The chat list is beside the chat. The menu button and the button on the list close it, and NOIR remembers the choice. Settings and tasks show the list and the open page together. Files, pictures, PDFs, web previews and code open in a panel beside the chat, and the menu of the chat opens a second chat there. With **Send to both chats** in the same menu, both get each message. Drag the bar between the two parts to change their width. While the AI works on the **Background Screen** of Phone Use, that screen is shown beside the chat instead of in the floating window. Fold the phone or leave NOIR, and it goes back to the floating window. The bar above it switches between touching and only watching, opens the floating window or the full screen, and stops the AI. **Sidebar width** under Appearance sets how wide the chat list may be.

**The AI's screen on any phone.** The floating window has a round button that puts the screen of the AI into the chat. Beside the chat on a wide or turned screen, above it on a phone that is held upright. While you write there, only its bar stays. If you prefer the floating window, turn off **The AI's screen beside the chat**. The menu of the chat can still show it.

**Split screen.** If the window is too low for a chat, for example with the phone turned, NOIR shows the steps of the AI in large text while it works, with a Stop button. The chat button brings the chat back. This works on every phone. You can drag text and files between NOIR and the app beside it, and open NOIR in a second window from the menu of the chat.

**Half open.** The layout follows the hinge from 20% closed, which is an angle of about 144°. The slider goes from 10% to 50%. Held like a book, nothing lies across the hinge. Standing on a table, the chat is above it and large buttons are below it.

**Front screen.** On the outer screen of a flip, NOIR shows the last answer, recent chats and tasks with large buttons. Swipe between them. Text that you start there is still in the field when you open the phone. For the tall outer screen of a fold this view is off at first. Your phone decides which apps may run on the outer screen, so you may have to allow NOIR in its settings.

**Keyboard.** Press Meta and / to see the shortcuts, for example Ctrl+N for a new chat.

## A Face for the AI

**Side panel.** Under Appearance, next to the sidebar width, **Side panel on the other side** puts the chat list on the right. It then opens from there too. **Face in the side panel** adds a second tab above the chats. It shows the face large, with what the AI does and how it feels.

**Settings → A face for the AI** sets how the AI looks: eyes, visor, robot, cat, an imported character, or your own picture. The drawn faces come in four color sets. Your own picture tilts, breathes, and has a ring that follows the voice. It is not part of the backups of the app. With [NOIR Sync](noir-sync.md#what-syncs), your own server and its website have it too.

- **A small face in text chats** sits at the end of a running answer and shows whether the AI thinks, uses a tool, or writes. It listens while you dictate, and it speaks when you have an answer read aloud. Turn it off to get the plain dot back.
- **In voice chats** shows the face in the bar of a voice chat, and a large one on the front screen of a flip and when a foldable stands on a table.
- **Show feelings** asks the AI to say how it feels with a hidden mark in its answer, such as `[face: curious]`. The app takes the marks out before the text is shown, spoken, copied, or saved, and remembers only where they were. This adds a short note to every request, but no extra request.

There are 35 feelings, from happy, loving and playful to confused, scared and tired. Some come with a sign beside the face, such as hearts, confetti or a question mark, and strong ones disturb the picture for a moment. If the AI sets no mark, the face follows its emojis, then telling words, then what it is doing. It keeps each feeling for a moment, so a long answer does not make it nervous. While an answer is read aloud, the face changes about where the text does.

### Characters

A character is a painted picture that moves: it blinks, talks, breathes, tilts its head, and shows feelings. Tap **Import** and choose a `.noirface` file. You can import as many as you like, and each one gets a tile. Below the tiles you can rename or delete the character that is chosen. NOIR checks the file first. With [NOIR Sync](noir-sync.md#what-syncs), the character that is chosen is on your own server too, and the others stay on the phone. Characters are not part of the backups of the app, so keep the files.

A `.noirface` file is a ZIP file without a password:

- `body.webp` or `body.png`: the character on a transparent background.
- `back.webp` or `back.png`, if you like: a picture that stays still behind it.
- `friend.webp` or `friend.png`, if you like: a small figure on the shoulder. It moves on its own, reads along while the AI works, and hides when the character is scared or angry.
- `character.json`: where the eyes, brows, mouth, ears, neck and so on are, on a square of 1024 × 1024. What you leave out does not move. The smallest one is `{"format": 1, "name": "Robin", "body": [0, 0, 1024, 1024]}`. All fields are described in `FaceCharacter.kt`.

Pictures can have up to 2048 pixels on each side and 8 MB each.

With **Reduce Motion**, the face changes but does not move.

## Motion & Feedback

- **Reduce Motion** reduces continuous and large spatial movement while retaining fades, direct gestures, and useful state feedback.
- **Haptic Feedback** controls supported vibration feedback.

## Bubbles

From Android 11 on, chats can be bubbles over other apps, as in messengers. Turn on **Chats as bubbles** in **Settings → Interaction**. An answer that arrives while NOIR is closed then comes as a bubble. The menu of a chat has **Open as bubble**. Android decides whether an app may show bubbles; if it does not allow it yet, NOIR opens the right page.

## Chat Display

- **Stick to Bottom** follows new content automatically while a response is generating.
- **Message Scroll Buttons** shows shortcuts on the right while scrolling. Turn it off to hide the shortcuts and keep the full message list in More.
- **Blur Effects** blurs the top of the chat list beneath the toolbar. Disable it to reduce rendering cost.
- **Parse $…$ as Inline Math** treats single-dollar expressions as inline math. When disabled, they remain ordinary text; other math delimiters are unchanged.
- **Thinking & Tool Blocks** offers Timeline or Grouped. Grouped preserves chronological order and merges consecutive thinking, tool, and image blocks. Saved Compact preferences and older Settings backups automatically use Grouped.
- **Thinking Segments** chooses whether a segment opens as a card or bottom sheet. This selector is shown only with Grouped.
- **Auto-Expand Active Group** is available only with Grouped Timeline and Card thinking segments. It expands the current group and collapses it when the model moves on.

## Font

Choose NOIR's bundled font, the system font, or a custom font. The custom-file picker appears only for **Custom**. NOIR validates imported font files and rejects an invalid file; switching away from Custom removes the imported copy managed by NOIR.
