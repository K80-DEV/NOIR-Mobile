# NOIR Sync { #noir-sync }

NOIR Sync connects the app to your own [NOIR](https://github.com/K80-DEV/noir) server. Chats and account data move between the website and the phone, and you can answer the server's command requests from the app.

## Connect { #connect }

1. Open **Settings → Data Control → NOIR Sync**.
2. Enter the HTTPS address, your username and your password, then select **Sign in**.

If your server has a certificate from a public authority, such as Let's Encrypt, the app tells you that the connection is secure and shows the address once. Select **Continue**. The certificate may be renewed at any time.

If the server made its own certificate, the app warns you and shows a code before it sends your password. On a device that already trusts the website, open **Settings → Tools & connections → NOIR app** and compare the two codes. Continue only if they match. From then on the app accepts only this certificate and asks again when it changes. You can also choose the certificate file yourself.

NOIR can serve HTTPS itself. Behind a proxy such as Caddy on the same machine, the owner first allows it on the website
under Settings, Connection & TLS. The proxy can then read what is synced.

With **Stay signed in on this phone**, the session is saved encrypted with a key that cannot leave the phone. Your password is not saved. **Sign out** ends the session on the server as well. If you lose the phone, open the website and choose **Log out all devices**.

## Sync chats { #sync-chats }

**Sync all chats and account data** copies chats in both directions, including attachments and history. Long chats are sent in pieces, and an interrupted sync continues where it stopped. A chat that has not changed is not sent again.

Changes on both sides are merged. If both sides continued the same chat, open **Options** next to it and choose which version to keep. The other version is replaced permanently.

Turn on **Sync automatically** to do this while the app is open and once more when you leave it.

## Approve commands { #approve-commands }

When NOIR wants to run a command after reading something from outside, such as a web page or a file, it asks first. The question appears in the app and on the website. Answer it in either place within five minutes. The server's owner can approve every command. An administrator can approve commands from their own chats.

- **Approve** runs this command once.
- **Deny** tells the assistant not to run it.
- **Later** hides the question. It stays on the NOIR Sync page until it expires.

**Ask about commands when the app is closed** keeps a connection open, so requests arrive as notifications. Android shows a permanent notification for it. A short command can be approved from the notification after you unlock the phone. A long command opens in the app so that you can read all of it. On Android 11 and older, approval always happens in the app.

### Run commands without asking { #run-without-asking }

This is off by default and applies to all chats of your account on the server. You can also change it on the website under **Settings → Passwords & approvals**.

If a web page, mail or file tricks the assistant, its commands then run on your server without a question. `ssh_run` and `run_with_secret` use saved credentials and still ask the owner. The setting is not available when the server was started with `NOIR_SHELL_APPROVAL=always`.

Commands on devices that you added to the phone have their own setting under **Settings → Shell**.

## Name your agent { #agent-name }

Notifications use the name of your agent on the server. To choose another one, open **Settings → Appearance → Agent name in notifications**.

## Names from Agora { #names-from-agora }

When you import an Agora backup, prompts that call the app Agora are changed to NOIR, and so are prompts that were already stored. Chats, file paths, links and Portuguese text, where "agora" means "now", stay as they are.
