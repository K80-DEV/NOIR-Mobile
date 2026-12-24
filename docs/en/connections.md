# Connections { #connections }

Connect a service under **Settings → Connections**, and the assistant can read from it. None of the tools change anything there. The NOIR server has the same connections with the same tools.

| Service | What the assistant can read | What you need |
| --- | --- | --- |
| GitHub | Your repositories, notifications and Actions runs | An access token |
| Google | Gmail, today's calendar, the list of your Drive files | Your own OAuth client of the type "Desktop app" |
| Microsoft 365 | Outlook mail, today's calendar, the main OneDrive folder | The client ID of your own app registration |
| Home Assistant | Devices, sensors and their states | A long-lived access token |
| Nextcloud | Folders and text files | An app password |
| OPNsense | Version, waiting updates and services | An API key and its secret |

Each page says where to create the token. Give it no more rights than it needs. NOIR checks the connection before it saves it.

The model only learns of tools whose service is connected and switched on. For a single chat, you can turn all of them off in the chat's tool list. What a tool returns becomes part of the chat, so the model provider you chose can read it. It also counts as outside content: after that, the assistant asks before it opens an address that it put together itself.

## Google and Microsoft { #google-microsoft }

Both let only registered apps in, and NOIR has no registration of its own. You create one for yourself, and your data goes to nobody but the service and your model provider.

For Google, create a project in the Google Cloud console, switch on the Gmail, Calendar and Drive APIs, and create an OAuth client of the type **Desktop app**. As long as the app is in testing, Google ends the sign-in after 7 days. Publish it to avoid that. Google then warns that it has not verified the app, which is your own.

For Microsoft, register an app in Entra for all account types and turn on **Allow public client flows**. NOIR shows a code that you enter on Microsoft's page.

**Disconnect** also ends the access at Google. At Microsoft, remove the app in your account settings.

## Your own servers { #own-servers }

Home Assistant, Nextcloud and OPNsense can have a private address. A token goes over plain `http://` only inside your own network. If Android cannot check a server's certificate, for example because the server made it itself, NOIR shows its fingerprint and sends nothing secret until you accept it. From then on it accepts only this certificate.

## Where the tokens are { #tokens }

They are encrypted with a key that cannot leave the phone. They are not in exports or backups. If the phone cannot encrypt, NOIR does not save them. To have the same keys on your NOIR server, see [Sync API keys and connections](noir-sync.md#sync-keys).
