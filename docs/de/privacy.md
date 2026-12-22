# Datenschutz und Sicherheit { #privacy-security }

NOIR ist ein BYOK-Kunde. Es wird kein Relais für Chat-Abschlüsse betrieben: Anfragen gehen von Ihrem Gerät an den von Ihnen konfigurierten Anbieter, Modellserver oder Tool-Endpunkt.

## Auf dem Gerät gespeicherte Daten { #data-stored-on-the-device }

Konversationen, Nachrichtenbäume, Aufgaben, Schleifen, Erinnerungen, Eingabeaufforderungen, Anhänge und Werkzeugmedien werden in von NOIR verwalteten Datenbanken/Dateien gespeichert. Gewöhnliche Einstellungen Verwenden Sie Android-Einstellungen. Geheime Einstellungen verwenden normalerweise einen AES-256-GCM-Umschlag, der vom Android-Keystore unterstützt wird. Der alte Klartext bleibt lesbar und der Verschlüsselungsfehler speichert absichtlich den Klartext, anstatt den Wert zu verlieren.

Das Löschen von App-Daten oder die Deinstallation der App entfernt die von App verwalteten Daten, es sei denn, Android Backup oder ein exportiertes Archiv bewahren sie auf.

## Wenn Daten das Gerät verlassen { #when-data-leaves-the-device }

Nur von Ihnen verwendete Funktionen erstellen den entsprechenden Traffic:

- Chat-, Titel-, Transkriptions-, Bild- und Einbettungsanfragen gehen an das ausgewählte Modell / den ausgewählten Anbieter
- Webabfragen gehen an den ausgewählten Suchanbieter
- MCP-Anrufe gehen zu aktivierten MCP-Servern
- Conch- oder SSH-Operationen gehen zu konfigurierten Geräten
- Remote sendet Anfragen, Antworten und ausgewählte Uploads an den konfigurierten Filo-Computer und empfängt Verlauf und angeforderte Bilder
- OpenAI und ChatGPT-Konto erhalten die Konversations-ID als Eingabe-Cache-Schlüssel. Benutzerdefinierte OpenAI-Endpunkte erhalten es, wenn das Caching aktiviert ist
- Update-Checks Rufen Sie Release-Metadaten beim App-Start ab, höchstens einmal pro Tag
- Das Bewertungsformular gehört zum ursprünglichen Agora-Projekt. Es sendet nur Bewertung, Name, E-Mail und Kommentar, die Sie eingeben, an `https://newoether.com/api/rating`.
- Nach einem Absturz behält NOIR einen Bericht auf dem Telefon und fragt beim nächsten Start danach. Wenn Sie zustimmen, öffnet Ihre E-Mail-App einen Entwurf an `Kat@K80.DEV`. Nichts verlässt das Telefon, bis Sie diese E-Mail senden. Darin steht auch Ihre E-Mail-Adresse. Der Bericht enthält Stacktrace, App- und Android-Version, Gerätehersteller und -modell, Zeitpunkt und begrenzte Diagnose-Tags, aber keine Gesprächstexte oder Zugangsdaten.

Absturzberichte werden niemals automatisch hochgeladen und enthalten keine Konversationstexte, Anmeldeinformationen oder Gerätekennungen. NOIR hat keinen allgemeinen Analyse- / Telemetriepfad.

## Backups und Geheimnisse { #backups-and-secrets }

A `.agora` Export ist ein Zip-Archiv. Wenn Sie API-Schlüssel/Secrets explizit einschließen, werden diese Werte im Archiv unverschlüsselt. Halten Sie diese Datei privat und löschen Sie Kopien, die Sie nicht mehr benötigen.

## Proxy und Transport { #proxy-and-transport }

Der konfigurierte Netzwerk-Proxy deckt gemeinsamen HTTP-Client-Datenverkehr ab, nicht direkte SSH, Inferenz bei der Geräte oder Sandbox-Prozessnetzwerke. TLS und Endpunktvertrauen sind immer noch wichtig. Die Conch-Anwendungsschichtverschlüsselung erfordert einen API-Schlüssel. Blank-Key Conch verwendet Plain JSON und stützt sich auf HTTPS für die Vertraulichkeit des Transports.

Überprüfen Sie die Endpunkt-URLs, Serverzertifikate, Anbieterbedingungen und Tool-Berechtigungen, bevor Sie sensible Inhalte senden.
