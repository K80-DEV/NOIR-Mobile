# Erste Schritte { #getting-started }

NOIR benötigt Android 8.0 oder höher. Wählen Sie während der Einrichtung einen gehosteten Anbieter oder ein lokales Modell aus.

## Installieren { #install }

Lade NOIR von der [Seite mit den Releases auf GitHub](https://github.com/K80-DEV/noir-mobile/releases) herunter. Eine [Linux-Sandbox](sandbox.md) ist dabei, wenn du sie einschaltest.

## Ersteinrichtung { #first-setup }

1. Öffnen Sie die Konversationsschublade und wählen Sie **Einstellungen**.
2. Öffnen Sie **Anbieter**. Melden Sie sich mit **ChatGPT-Konto** oder **DeepSeek-Konto** an, geben Sie Anmeldeinformationen für einen API-Anbieter ein oder konfigurieren Sie ein lokales Modell. Siehe [Lokale Modelle](local-model.md). Die Kontoanmeldung ist auch auf dem Willkommensbildschirm verfügbar.
3. Öffnen Sie **Modelle**, synchronisieren Sie Anbietermodelle und aktivieren Sie die Modelle, die Sie verwenden möchten.
4. Kehren Sie zu einem Gespräch zurück und wählen Sie ein Modell in der unteren Leiste aus.
5. Senden Sie eine Nachricht.

Anfragen gehen direkt an den für den ausgewählten Anbieter konfigurierten Endpunkt. Überprüfen Sie [API-Anbieter](provider.md), [Modelle](models.md) und [Datenschutz und Sicherheit](privacy.md).

## Aus der Quelle bauen { #build-from-source }

Das aktuelle Projekt zielt auf Android SDK 36 ab und verwendet den Repository-Build-Workflow mit JDK 21. Android Studio und die erforderlichen Android SDK/NDK-Komponenten müssen installiert sein. Befolgen Sie die Repository-Anweisungen und verwenden Sie die Root-Build-Skripte, anstatt eine ältere SDK / JDK-Baseline anzunehmen.

## Optionale Einrichtung { #optional-setup }

- Konfigurieren Sie den Kontext und Compact unter [Kontext](context.md).
- Aktivieren Sie externe Werkzeuge unter [Werkzeugaufrufe](tools.md).
- Importieren Sie ein GGUF-Modell unter [Lokale Modelle](local-model.md).
- Konfigurieren Sie Sprache und Erscheinungsbild unter [Darstellung](appearance.md) und [Sprache](language.md).
