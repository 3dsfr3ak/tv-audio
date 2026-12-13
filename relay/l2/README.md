# AirPlay 2 auf einem Sony Bravia (Android TV 9) ohne Root

Ziel: Der Fernseher ist ein vollwertiger AirPlay-2-Endpoint und lässt sich mit
einem HomePod zu einer Multiroom-Gruppe zusammenfassen.

Erreicht am 13.12.2026 auf einem Bravia mit Android TV 9 (Kernel 4.9.125,
armv7l), App-Stand 1.9.2.

> [!IMPORTANT]
> **Sender und Empfänger müssen im selben L2-Segment sein.** mDNS (`_airplay._tcp`) und
>PTP werden nicht geroutet. Hängt das iPhone in einem anderen WLAN, einem Gastnetz
>oder einer anderen VLAN, findet es den Fernseher nicht sauber – die Verbindung
>kommt zustande, aber es folgt keine RTSP-Anfrage und kein PTP. Das äußert sich wie
>ein Empfängerdefekt, ist aber eine Netztopologie-Frage.

> [!WARNING]
> **Diese Variante arbeitet mit ARP-Spoofing.** Der Relay gibt sich gegenüber dem
> Sender als Empfänger aus – ein ARP-MITM auf Layer 2 –, damit die unicast an den
> Fernseher adressierten PTP-Pakete bei ihm ankommen. Das ist ein bewusster
> Eingriff in die ARP-Tabellen der beteiligten Geräte und nur im eigenen Netz mit
> eigenen Geräten vertretbar.
>
> Folgen im Betrieb: Solange der Relay läuft, geht der gesamte Verkehr des
> erkannten Senders zum Fernseher über den Relay-Host. Fällt der Host aus, ist
> der Fernseher für dieses Gerät nicht erreichbar. Beim Beenden des Dienstes
> werden die ARP-Einträge wieder korrigiert.
>
> Wer keinen Eingriff auf Layer 2 will, nimmt die geroutete Variante in
> [`../README.md`](../README.md): Dort liegt der Relay als Gateway ohnehin auf dem
> IPv4-Pfad und übersetzt nur den Zielport.

Die technische Beschreibung, warum das funktioniert und welche Sperren dafür
umgangen wurden, steht in **[DOKUMENTATION.md](DOKUMENTATION.md)**.

## Warum das überhaupt schwierig ist

AirPlay 2 braucht für Multiroom eine PTP-Uhr. Die liefert `nqptp`, und das muss
dafür UDP **319/320** binden. Auf Linux dürfen das nur Prozesse mit
`CAP_NET_BIND_SERVICE` bzw. root. Android-Apps haben das nicht, und Kernel 4.9
kennt `net.ipv4.ip_unprivileged_port_start` noch nicht – der Wert 1024 ist dort
hart verdrahtet. Ohne `su` fiel die App deshalb bisher auf „classic AirPlay"
(AirPlay 1) zurück.

Zweite Hürde: Der Sender adressiert PTP **unicast an die IP des Empfängers**.
Ein anderer Host im Netz sieht diese Pakete also nicht – er muss die Adresse des
Empfängers selbst beantworten (ARP-Poisoning).

## Aufbau

```
iPhone ──RTSP (7100, IPv6)──► Sony TV  (shairport-sync, AirPlay 2 buffered)
   │                              ▲
   │  PTP unicast (IPv4) 319/320  │
   └──► Host ─────────────────────┘
        (ARP für den TV, iptables DNAT 319→1319, 320→1320)

Sony TV: nqptp lauscht auf 1319/1320 (unprivilegiert, App-UID)
```

Die RTSP-Session läuft über IPv6 link-local, das PTP über IPv4 – daher der
Adress-Split zwischen Shairport und NQPTP, den Patch 0005 abfängt.

## Änderungen an der App (`upstream/`)

| Ort | Änderung |
|---|---|
| `app/build.gradle` | `AIRPLAY_2_ENABLED` von `false` auf `true` |
| `Prefs.kt` | AirPlay-2-Default `true`; Online-Lyrics (`lrclib_enabled`) und animiertes Cover (`motion_artwork`) standardmäßig **an** |
| `app/build.gradle` | Versionsstand 1.9.2 (Codex' Neuaufbau: 1.9.1, App-Name „TV Audio") |
| `ReceiverService.kt` | `startRoot()` fällt ohne `su` auf `/system/bin/sh` zurück, statt auf AirPlay 1 umzuschalten |
| `ReceiverService.kt` | shm-Verzeichnis ins interne App-Verzeichnis (eine App-UID darf nicht nach `/data/media` schreiben) |
| `EngineStatus.kt` | Fortschreibung der gemeldeten Position; verankert wird nur, wenn sie sich ändert |
| `MainActivity.kt`, `LyricsPanel.kt` | Ticker laufen weiter, statt sich bei einem Hintergrund-Tick dauerhaft abzuschalten |
| `native/patches/nqptp/0004` | nqptp bindet 1319/1320 statt 319/320 |
| `native/patches/nqptp/0005` | nqptp lernt die Uhr beim ersten `Announce` von einer unbekannten Adresse |

Zwei Fehler, die dabei gefunden wurden und unabhängig von AirPlay 2 waren:

- **Position**: AirPlay 2 liefert die Position einmal pro Metadaten-Satz und
  wiederholt sie danach unverändert. Wird bei jeder Wiederholung neu verankert,
  steht die Fortschreibung. Verankert wird jetzt nur bei Änderung oder
  Wiedergabestart.
- **Ticker**: `progressTick` und der Lyrics-Ticker kehrten bei „nicht im
  Vordergrund" bzw. „noch keine Lyrics" zurück, ohne sich neu einzuplanen.
  Ein einziger solcher Tick hat die Anzeige dauerhaft eingefroren. Beide planen
  sich jetzt immer neu ein; `updateTimeline()` und `LyricsPanel.resume()`
  starten sie zusätzlich explizit.

Diagnose (`BraviaTimeline`-Logzeilen) ist hinter `-PdiagnosticLogs=1` verborgen
und im Normalbau aus.

## Bauen

Der Build läuft komplett in Podman auf dem CachyOS-Host, nicht auf dem Mac.

```bash
ssh user@203.0.113.5
cd ~/build
BRAVIA_KEYSTORE="$PWD/debug.keystore" \
  ./airplay2-relay-release/build.sh "$PWD/bravia-audio.apk"
```

Der Patch (`bravia-audio.patch`) wird auf einen frischen Clone von
`hkfuertes/shairport-android` angewendet. Ergebnis: `app-release.apk`,
armeabi-v7a, signiert mit `debug.keystore`.

```bash
adb install -r bravia-audio.apk
adb shell am force-stop local.bravia.airplay
adb shell monkey -p local.bravia.airplay -c android.intent.category.LEANBACK_LAUNCHER 1
```

`AIRPLAY_2` ist standardmäßig aktiv; nach einem früheren Lauf mit
`Prefs.disableRootFeatures` muss einmal `adb shell pm clear local.bravia.airplay`
laufen.

## Relay auf dem Host

```bash
sudo ~/airplay2-relay/install.sh            # installiert und (re)startet
sudo systemctl stop airplay2-ptp-relay      # räumt iptables, ip_forward und ARP auf
journalctl -u airplay2-ptp-relay -f         # Zustand beobachten (--verbose)
```

Der Dienst ermittelt alles selbst:

| Was | Wie |
|---|---|
| Empfänger | mDNS: `_airplay._tcp`, Name `TV Audio` (Default seit 1.9.1) oder `BRAVIA Audio` (`avahi-browse`) |
| Interface | `ip route get <empfänger>` |
| Host-Adresse | erste IPv4-Adresse dieses Interfaces |
| Sender | ARP-Anfragen für den Empfänger; **bestätigt** durch seine eigenen PTP-Pakete |

Nur bestätigte Sender werden dauerhaft übernommen. Alle anderen Kandidaten
werden nach `--candidate-ttl` (8 s) wieder freigegeben, inklusive korrigierender
ARP-Antwort. Gescannt wird nur in den ersten 90 s nach dem Start
(`--scan-window`) und nur solange kein Sender bekannt ist – im Leerlauf wird
niemand angefasst. Die vollständige Beschreibung der Erkennung steht in
`DOKUMENTATION.md`, Abschnitt 5.5.

`--exclude <ip>` hält einzelne Hosts dauerhaft heraus – in der Unit steht dort
die Admin-Maschine, damit `adb` direkt bleibt. `--peer <ip>[@mac]` pinnt einen
Sender fest, falls mDNS oder ARP einmal nicht greifen.

## Prüfpunkte

```bash
# nqptp läuft als App-UID und hat die Ports
adb shell 'ps -A | grep libnqptp.so; cat /proc/net/udp | awk "{print \$2}" | grep 0527'

# AirPlay 2 wird annonciert (gid/gcgl = Multiroom)
dns-sd -L "BRAVIA Audio" _airplay._tcp local.

# Modus und Fortschritt
adb logcat -s Shairport:V | grep -i buffered
```

Ein erfolgreicher Start sieht so aus:

```
Shairport: Connection 1: AirPlay 2 Buffered playback.
           Source: "iPhone". AAC/48000/F24/2.
relay up: 198.51.100.20 via eth0 (203.0.113.5), receiver 02:00:00:00:00:20
```

## Einschränkungen

- **Der Relay ist ein L2-MITM für den Sender.** Während einer Session geht der
  Verkehr dieses Geräts zum TV über den Host. Fällt der Host aus, ist der TV für
  dieses Gerät nicht erreichbar.
- **IPv4 ist Pflicht.** PTP muss über IPv4 kommen; ein NDP-Angriff auf die
  IPv6-Adressen des TVs wurde getestet und von iOS ignoriert – der Code dafür ist
  wieder entfernt.
- **nqptp und shairport müssen zusammen aktualisiert werden** – sie teilen ein
  Shared-Memory-Interface mit eigener Versionsnummer.
- **Lyrics folgen der Sender-Position.** Für AirPlay 2 gibt es keine
  frame-genaue Abspielposition; ein Puffer-Versatz lässt sich über den
  Offset-Regler im Lyrics-Panel ausgleichen.
- Der TV muss eingeschaltet sein; ein Pi-/Apple-TV-Endpoint wäre wartungsärmer.
