# Connections { #connections }

Connect a service under **Settings → Connections**, and the assistant can use it. There are 151 services in 13 categories, from mail, calendars and tasks to Home Assistant, media servers and firewalls. The NOIR server has the same services with the same actions.

To add one, tap **Add a connection** and pick or search a service. Its page says where to create the key. Give the key no more rights than it needs. NOIR checks the connection before it saves it; if the service is not reachable right now, you can save it anyway. You can connect several of the same kind, for example two Home Assistants, and give each its own name.

## What the assistant may do { #permissions }

Every action belongs to one of five kinds. For each connection you choose **Allow**, **Ask me** or **Off**:

| Kind | At first |
| --- | --- |
| Read | Allow |
| Create and change | Ask me |
| Send to others | Ask me |
| Delete, stop or restart | Ask me |
| Access rights and secrets | Off |

Under **Features** you can also limit single parts of a service, such as the VPN of a firewall: always ask, only reading, or off. If two settings differ, the stricter one counts. Tap a part to see its actions.

When the assistant has to ask, a question in the chat shows the exact action with all its values. You can allow it once or, unless it deletes something, for 15 minutes in this chat. After a no, it does not ask again in the same turn.

**Allow** means without a question, also when a web page or a mail in the chat talked the assistant into it. Use it only for what you could live with.

If no action fits, the assistant can call any other address of the service. NOIR then works out what kind of action that is and treats it by the same rules. What it does not recognise counts as strictly as possible.

## Mail and Proton { #mail }

**E-mail (IMAP and SMTP)** works with every provider that offers both. Enter the server for reading and the one for sending, and usually an app password. The connection is always encrypted.

Proton has no open access to mail. Its own program Proton Mail Bridge does, with a paid plan, but it only answers on the computer it runs on. Connect Proton in NOIR on the server then. From the phone it works only if you make Bridge reachable in your network.

The model only learns of tools whose service is connected and switched on. For a single chat, you can turn all of them off in the chat's tool list. What a tool returns becomes part of the chat, so the model provider you chose can read it. It also counts as outside content: after that, the assistant asks before it opens an address that it put together itself.

## Google and Microsoft { #google-microsoft }

Both let only registered apps in, and NOIR has no registration of its own. You create one for yourself, and your data goes to nobody but the service and your model provider.

For Google, create a project in the Google Cloud console, switch on the APIs you want to use, and create an OAuth client of the type **Desktop app**. As long as the app is in testing, Google ends the sign-in after 7 days. Publish it to avoid that. Google then warns that it has not verified the app, which is your own.

For Microsoft, register an app in Entra for all account types and turn on **Allow public client flows**. NOIR shows a code that you enter on Microsoft's page.

**Everything** asks both for the rights to change things as well; the choices above still decide what the assistant may do with them. A connection from an older version of NOIR can only read. Sign in again to allow more. Teams needs a work or school account.

**Disconnect** also ends the access at Google. At Microsoft, remove the app in your account settings.

## Your own servers { #own-servers }

Services at home can have a private address. A token goes over plain `http://` only inside your own network. If Android cannot check a server's certificate, for example because the server made it itself, NOIR shows its fingerprint and sends nothing secret until you accept it. From then on it accepts only this certificate.

## Where the tokens are { #tokens }

They are encrypted with a key that cannot leave the phone. They are not in exports or backups. If the phone cannot encrypt, NOIR does not save them. To have the same keys on your NOIR server, see [Sync API keys and connections](noir-sync.md#sync-keys).
