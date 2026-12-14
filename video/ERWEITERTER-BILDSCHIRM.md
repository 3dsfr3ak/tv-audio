# Erweiterter Bildschirm (AirPlay Display Extension) – Recherchestand

Stand 14.12.2026, nach dem Test vom 13.12.2026. Ergebnis vorweg: **Mit diesem
Empfänger nicht erreichbar.** Dieses Dokument hält fest, was geprüft wurde, was
daraus folgt und was ein zweiter Versuch bräuchte.

## 1. Worum es geht

| Modus | Was der Sender schickt | Was der Empfänger tut |
|---|---|---|
| **Spiegeln** | einen Videostrom, der den ganzen Bildschirm zeigt | dekodieren und anzeigen |
| **Erweiterter Bildschirm** („Als separate Anzeige verwenden") | einen zweiten, unabhängigen Displaystrom mit eigener Auflösung und Bildwiederholrate | als eigenständiger Monitor auftreten: Auflösung aushandeln, Stream anzeigen, Wechsel zur Laufzeit verkraften |

Der Unterschied ist nicht das Bild, sondern der **Vertrag**: Beim Spiegeln ist der
Empfänger eine Anzeigefläche. Beim erweiterten Bildschirm muss er ein Monitor
sein.

## 2. Was heute läuft

Der Video-Empfänger (`local.tv.audio.video`) besteht aus AirPlayer mit UxPlay und
beherrscht **Spiegeln**, inklusive FairPlay-Entschlüsselung, H.264-Decode und
Rendering. Ein erweiterter Bildschirm wird nicht angeboten.

Damit ist bereits der teuerste Teil vorhanden: Entschlüsselung und Dekodierung.
Es fehlt ausschließlich die Aushandlung.

## 3. Die getestete Hypothese

**Annahme:** macOS bietet die Option nur an, wenn der Empfänger sich als Gerät
meldet, das sie beherrscht. Der Video-Empfänger meldete sich als `AppleTV3,2` –
ein Apple TV der dritten Generation, für das macOS die Funktion grundsätzlich
nicht vorsieht.

**Umsetzung:** Der Build kann das annoncierte Modell überschreiben:

```bash
VIDEO_MODEL=AppleTV6,2 ./video/build.sh /pfad/debug.keystore /tmp/out.apk
```

Damit wurde `GLOBAL_MODEL` in `third_party/UxPlay/lib/global.h` ersetzt, neu
gebaut und installiert. Die Annonce war danach:

```
model=AppleTV6,2
features=0x5A7FFEF7,0x400
```

**Ergebnis:** macOS bot weiterhin **nur Spiegeln** an. Die Option „Als separate
Anzeige verwenden" erschien nicht.

**Rückbau:** Das ursprüngliche Video-APK wurde wieder installiert, die Annonce
lautet wieder `model=AppleTV3,2`. Der `VIDEO_MODEL`-Hook bleibt im Build, damit
der Versuch reproduzierbar ist.

## 4. Was daraus folgt

- **Das Modell ist nicht der Gate** – zumindest nicht allein.
- macOS prüft offenbar mehr. Naheliegende Kandidaten:
  - weitere Feature-Bits, insbesondere eine Kennzeichnung für Display-Erweiterung,
  - Pairing-/Trust-Zustand (ein echtes Apple TV verlangt eine Kopplung),
  - `srcvers`/Firmware-Angaben, die zu einem echten tvOS-Gerät passen müssten.
- **Ohne Referenzgerät ist das nicht bestimmbar.** Jeder weitere Versuch wäre
  Raten auf Bitmasken.

## 5. Was ein zweiter Versuch bräuchte

1. **Ein echtes Apple TV 4K** im selben Netz, Mac als Sender.
2. **Mitschnitte** desselben Vorgangs an beiden Empfängern:
   - mDNS: alle TXT-Schlüssel beider Endpunkte im Vergleich (nicht nur `model`),
   - RTSP: die `SETUP`-Plist – dort stehen Auflösung, Bildwiederholrate,
     Display-Kennung und die Erweiterungs-Flags,
   - Pairing: ob und wann eine Kopplung stattfindet.
3. Erst aus dem Unterschied lässt sich ableiten, welche Felder macOS prüft.

## 6. Was implementiert werden müsste

| Baustein | Aufwand |
|---|---|
| Fähigkeitsprofil (mögliche Auflösungen, Refresh, monitorähnliche Angaben) | mittel |
| Aushandlung eines zweiten, unabhängigen Displaystroms | hoch |
| Auflösungs-/Refresh-Wechsel zur Laufzeit | hoch |
| Mehrere gleichzeitige Video-Streams | hoch |

Alles davon ist undokumentiert. Es ist Reverse Engineering mit ungewissem
Ausgang – nicht eine Erweiterung, die man „einbaut".

## 7. Einordnung

Selbst Apple liefert das nur an Apple TV 4K/HD mit tvOS 13+, und mit
Einschränkungen (kein HiDPI, begrenzte Auflösungen). Ein Eigenbau würde Wochen
kosten und am Ende wahrscheinlich schlechter sein als ein Gerät für rund
150 Euro.

**Empfehlung:** Für einen echten zweiten Desktop ein Apple TV 4K verwenden.
Diesen Empfänger für Spiegeln und Audio behalten – beides läuft zuverlässig.

## 8. Reproduktion des Tests

```bash
# mit abweichendem Modell bauen
VIDEO_MODEL=AppleTV6,2 ./video/build.sh /pfad/debug.keystore /tmp/out.apk

# Annonce prüfen
avahi-browse -prt _airplay._tcp | grep -i video | grep -o 'model=[^"]*'

# zurückbauen: ohne VIDEO_MODEL bauen und installieren
./video/build.sh /pfad/debug.keystore /tmp/out.apk
```

Beide APKs müssen mit demselben Schlüssel signiert sein wie TV Audio, sonst
greift die geschützte Steuerung zwischen den Apps nicht.
