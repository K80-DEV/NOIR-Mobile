# NOIR Sync { #noir-sync }

NOIR Sync connects the app to your own [NOIR](https://github.com/K80-DEV/noir) server. Chats and account data move between the website and the phone, and you can answer the server's command requests from the app.

## Connect { #connect }

1. Open **Settings → NOIR Sync**.
2. Enter the HTTPS address, your username and your password, then select **Sign in**.

If your server has a certificate from a public authority, such as Let's Encrypt, the app tells you that the connection is secure and shows the address once. Select **Continue**. The certificate may be renewed at any time.

If the server made its own certificate, the app warns you and shows a code before it sends your password. On a device that already trusts the website, open **Settings → Connections → NOIR app** and compare the two codes. Continue only if they match. From then on the app accepts only this certificate and asks again when it changes. You can also choose the certificate file yourself.

NOIR can serve HTTPS itself. Behind a proxy such as Caddy on the same machine, first turn it on for your account on the website
under **Settings → Connections → NOIR app**. The owner can also do that for everyone. The proxy can then read what is synced.

With **Stay signed in on this phone**, the session is saved encrypted with a key that cannot leave the phone. Your password is not saved. **Sign out** ends the session on the server as well. If you lose the phone, open the website and choose **Log out all devices**.

## Second step and passkeys { #second-step }

If your account asks for a code after the password, the app shows a field for it. Use the code from your authenticator app or a recovery code.

**Sign in with a passkey** opens your server in the browser of the phone, because a passkey belongs to the server's address. Afterwards, tap **Open the NOIR app**. Set up the passkey on the website first, under **Settings → Passwords & approvals → Signing in**. It needs a host name and a certificate that the phone trusts. If you use key sync, it asks for your password once more after a sign-in with a passkey.

## Sync chats { #sync-chats }

**Sync all chats and account data** copies chats in both directions, including attachments and history. Long chats are sent in pieces, and an interrupted sync continues where it stopped. A chat that has not changed is not sent again.

Changes on both sides are merged. Sometimes only you can decide, for example when both sides continued the same chat, or when a chat is on both sides but was never linked. NOIR Sync then shows **Needs your choice** at the top. Open it and choose under **Options** which version to keep. The other version is replaced permanently. For account data, your choice applies to all the items listed there.

While you are signed in, an icon in the chat list shows the state of each chat since the last sync:

- a cloud with a check mark: synced with NOIR
- a cloud with an arrow: changes on the phone that are not synced yet
- a crossed-out cloud: only on this phone
- a red warning: needs your choice

Turn on **Sync automatically** to do this while the app is open and once more when you leave it.

## Choose what syncs { #what-syncs }

**What syncs** has a switch for each part: chats, memories, system prompts, skills, settings, profiles, tasks, and the face with your own picture or the character that is chosen. Everything is on at first. The website has the same list under **Settings → Connections → NOIR app**, and a change on one side reaches the other with the next sync.

What is off stays as it is on both sides, and nothing is deleted. When you turn it on again, the sync goes on from where it was. You can still send or fetch a single chat by hand.

If the face was changed on both sides, the one on the phone wins. API keys and the files of the sandbox have their own switches.

## Sync API keys and connections { #sync-keys }

This is off by default. Turn on **Sync API keys and connections** and enter the password of your NOIR account. Then these are the same on the phone and in your account on the server:

- provider keys: OpenAI, Anthropic, Google Gemini, Open Router, Groq, Mistral, Together AI, Chutes and Featherless
- search keys: Brave, Serper and Tavily
- [connections](connections.md), except Google and Microsoft, where every device signs in itself, and services whose address is the device itself, such as `localhost`. What the assistant may do stays a choice of each device

A change on one side reaches the other with the next sync. If the keys are different at the start, NOIR Sync asks which one to keep. A key of the phone that is replaced this way stays in the provider's list, but is not used. Deleting a key only deletes it on one side, so delete it on both to get rid of it.

Not included: Google and Microsoft, which need a sign-in on each device, the account sign-ins of ChatGPT, DeepSeek and OpenCode, custom providers, Ollama, MCP servers, SSH devices and the server's key for images and speech.

The website never shows a saved key. The app can read them only in the sign-in for which you entered the password, so someone who takes over a browser session cannot. The connection must be HTTPS. If you use a proxy such as Caddy, it can read the keys on their way, as it can read everything else. **Sign out** or turning the switch off ends the access. The keys then stay where they are.

If you lose the phone, choose **Log out all devices** on the website and replace the keys at their providers.

## Approve commands { #approve-commands }

When NOIR wants to run a command after reading something from outside, such as a web page or a file, it asks first. The question appears in the app and on the website. Answer it in either place within five minutes. The server's owner can approve every command. An administrator can approve commands from their own chats.

- **Approve** runs this command once.
- **Deny** tells the assistant not to run it.
- **Later** hides the question. It stays on the NOIR Sync page until it expires.

**Ask about commands when the app is closed** shows requests as notifications. A short command can be approved from the notification after you unlock the phone. A long command opens in the app so that you can read all of it. On Android 11 and older, approval always happens in the app.

### How requests arrive { #push-messages }

By default the app keeps its own connection to the server. That uses some battery, and Android shows a permanent notification for it.

A push app replaces this connection, so the permanent notification goes away. NOIR works with every app that supports [UnifiedPush](https://unifiedpush.org/users/distributors/), for example Sunup, ntfy or NextPush for Nextcloud. Set the push app up first, then choose it below the switch and select **Send test message**.

The push provider sees when a message comes, but not what is in it: the server encrypts each message for your phone. Google's service is not involved unless the push app you choose uses it.

If your push server is in your own network, the owner of the NOIR server allows it once, in the app or on the website under **Settings → Connections → NOIR app**. Without that, NOIR sends nothing to private addresses. The NOIR server needs to reach the push server, and a push server outside your network must use HTTPS.

A request can arrive without your VPN. To answer it, the phone still needs to reach your NOIR server. If the push app is removed or stops, the app tells you and uses its own connection again.

### Run commands without asking { #run-without-asking }

This is off by default and applies to all chats of your account on the server. You can also change it on the website under **Settings → Passwords & approvals**.

If a web page, mail or file tricks the assistant, its commands then run on your server without a question. `ssh_run` and `run_with_secret` use saved credentials and still ask the owner. The setting is not available when the server was started with `NOIR_SHELL_APPROVAL=always`.

Commands on devices that you added to the phone have their own setting under **Settings → Shell**.

## Name your agent { #agent-name }

Notifications use the name of your agent on the server. To choose another one, open **Settings → Appearance → Agent name in notifications**.

## Names from Agora { #names-from-agora }

When you import an Agora backup, prompts that call the app Agora are changed to NOIR, and so are prompts that were already stored. Chats, file paths, links and Portuguese text, where "agora" means "now", stay as they are.
