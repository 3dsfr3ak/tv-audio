# AirPlay 2 mit NQPTP auf Android TV

## Netzwerkpfad

AirPlay 2 verwendet PTP zur Synchronisation der Wiedergabe. Der Sender adressiert die PTP-Pakete an den jeweiligen Empfänger. Die Beispielregeln setzen deshalb ein Gateway voraus, das bereits auf dem IPv4-Pfad zwischen Sender und Fernseher liegt. Die AirPlay-Steuerverbindung und die Audioübertragung haben ihren eigenen Netzwerkpfad.

```mermaid
flowchart LR
    Sender["AirPlay-Sender"] -->|"PTP · UDP 319 und 320"| Gateway["Konfiguriertes IPv4-Gateway"]
    Gateway -->|"PTP · UDP 1319 und 1320"| Clock["NQPTP auf Android TV"]
    Clock -->|"Uhrdaten im App-Speicher"| Audio["Shairport Sync"]
```

Die [nftables-Vorlage](tv-audio-ptp.nft) ändert nur den UDP-Zielport für das konfigurierte Sender-Empfänger-Paar. Sie lässt die ursprüngliche Quelladresse und den Quellport erhalten. Die Netzwerkeinrichtung muss sowohl die AirPlay-Erkennung per mDNS als auch die Erreichbarkeit des AirPlay-Empfängers zulassen.

## Der Takt gehört zum Fernseher

NQPTP läuft auf dem Fernseher, damit die Empfangszeitstempel und die Audiowiedergabe auf dieselbe lokale Uhr bezogen werden. Das Gateway leitet die Zeitpakete weiter. Ein direkt auf dem Gateway gemessener Offset würde sich auf dessen Uhr beziehen.

- [Patch 0004](../native/patches/nqptp/0004-android-listen-on-unprivileged-relay-ports.patch) verschiebt die Listener auf UDP 1319 und 1320. Damit kann NQPTP unter der Android-App-UID laufen.
- [Patch 0005](../native/patches/nqptp/0005-android-learn-a-relayed-clock-source.patch) lässt NQPTP beim PTP-Announce eine Uhr erfassen, wenn die AirPlay-Steuerverbindung und der PTP-Verkehr unterschiedliche Adressfamilien verwenden.
- Shairport Sync liest die Uhrdaten aus Shared Memory im internen App-Verzeichnis. Die beiden nativen Komponenten sollten zusammen aktualisiert werden, weil das Format der Uhrdaten auf beiden Seiten übereinstimmen muss.

## Diagnose und Abnahme

| Beobachtung | Prüfen |
| --- | --- |
| Der Fernseher fehlt im AirPlay-Menü. | mDNS-Erkennung und Erreichbarkeit der AirPlay-Steuerverbindung prüfen. |
| Der Fernseher ist sichtbar, die Wiedergabe startet jedoch nicht. | Prüfen, ob NQPTP auf dem Fernseher läuft und ob die Zähler der beiden Regeln in `nft list table ip tv_audio_ptp` bei einem Wiedergabeversuch steigen. |
| Der Fernseher spielt allein, aber die Gruppe hat hörbaren Versatz. | Erst die lokale Wiedergabe, dann Start, Pause, Titelwechsel und längere Gruppenwiedergabe prüfen. Schwankende Laufzeit oder Paketverlust auf dem PTP-Pfad können die Synchronisation beeinträchtigen. |

NQPTP beobachtet die Uhr in diesem Aufbau passiv. Die Netzlaufzeit kann deshalb als kleiner Offset in die Schätzung eingehen. Die geroutete Vorlage ist syntaxgeprüft. Die Abnahme der Multiroom-Synchronisation erfolgt im jeweiligen Zielnetz.

Die [Einrichtungsanleitung](README.md) beschreibt, wie die Vorlage auf einer eigenen Netzwerkinfrastruktur eingesetzt wird.
