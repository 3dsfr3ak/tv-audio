# AirPlay 2 mit NQPTP ohne Root – wie die Implementierung funktioniert

Diese Dokumentation beschreibt den **Mechanismus**, nicht die Bedienung. Die
Bedienung steht in `README.md`.

Erreicht auf einem Sony Bravia `Bravia (Android TV 9)` (Android TV 9, Kernel 4.9.125,
armv7l), App-Stand 1.9.0. Weder der Fernseher noch das iPhone wurden modifiziert;
Root wird an keiner Stelle benötigt.

---

## 1. Das Ziel und warum es nicht einfach ist

AirPlay 2 unterscheidet sich von AirPlay 1 (RAOP) in einem Punkt, der alles
Weitere nach sich zieht: **mehrere Empfänger müssen sample-genau zueinander
spielen**. Dafür braucht jeder Empfänger eine präzise Vorstellung davon, wie
seine eigene Uhr zur Uhr des Senders steht. Apple benutzt dafür **PTP**
(IEEE 1588), nicht das grobe NTP aus AirPlay 1.

Auf Linux übernimmt diesen Teil `nqptp` („Not Quite PTP") von Mike Brady. Und
genau hier stehen zwei Sperren, die nichts miteinander zu tun haben:

### Sperre 1 – privilegierte Ports

`nqptp` öffnet UDP **319/320**. Auf Linux dürfen Ports unter 1024 nur Prozesse
mit `CAP_NET_BIND_SERVICE` oder root binden. Auf einem normalen Linux ersetzt man
root durch eine Capability in der systemd-Unit. Auf Android geht das nicht:

- Apps laufen als `untrusted_app`, ohne jede Capability.
- Der Kernel 4.9 hat `net.ipv4.ip_unprivileged_port_start` noch gar nicht
  (eingeführt in 4.11). Der Wert 1024 ist dort **hart verdrahtet** und nicht
  konfigurierbar.
- Sony liefert ein `user`-Build aus: kein `adb root`, kein `su`.

Die App hat deshalb bisher erkannt, dass kein `su` vorhanden ist, und ist auf
„classic AirPlay" (AirPlay 1) zurückgefallen – siehe `ReceiverService.startRoot()`
und die Logzeile `No su; starting classic AirPlay`.

### Sperre 2 – PTP ist Unicast an die Empfängeradresse

Der naheliegende Gedanke „dann hört ein anderer Rechner im Netz eben mit" greift
nicht. `nqptp` tritt keiner Multicast-Gruppe bei; im Quellcode gibt es kein
`IP_ADD_MEMBERSHIP` und keine Referenz auf `224.0.1.129`. Es **bindet nur** auf
0.0.0.0:319/320 und empfängt, was der Sender **direkt an die IP des Empfängers**
adressiert.

Ein anderer Host im selben Netz sieht diese Pakete also nicht – sie gehen per
Switch direkt an den Fernseher. Wer sie abfangen will, muss die **Adresse des
Empfängers selbst beantworten**.

---

## 2. Lösung im Überblick

```
                       ┌──────────────────────────────────────────┐
   RTSP 7100 (IPv6)    │  Sony TV                                 │
  ┌───────────────────►│  shairport-sync  ──airplay 2 buffered──┐ │
  │                    │        ▲                               │ │
  │                    │        │ POSIX shm                     ▼ │
  │                    │  nqptp  ┴──────────────────────  AAudio │
  │                    │  (App-UID, 1319/1320)                  │
  │                    └───────────────▲──────────────────────────┘
  │                                    │ PTP, umgeschrieben 319→1319
  │                                    │
┌─┴────────────────────────────────────┴─────────────────────────┐
│  Host (Linux, kein Android)                                    │
│  arpspoof für 198.51.100.20 + iptables DNAT 319→1319, 320→1320 │
│  leitet allen übrigen Verkehr unverändert weiter               │
└─▲──────────────────────────────────────────────────────────────┘
  │ PTP unicast IPv4 an 198.51.100.20:319/320
  │
┌─┴──────────────┐
│ iPhone         │
└────────────────┘
```

Drei Bausteine, jeder für sich klein:

1. **nqptp lauscht auf 1319/1320** statt 319/320 (zwei Konstanten).
2. **Die App startet nqptp ohne `su`** als eigenen Benutzer.
3. **Ein Relay** auf einem anderen Host nimmt die PTP-Pakete an, die an den
   Fernseher adressiert sind, und schiebt sie auf 1319/1320.

Entscheidend ist, dass **kein Paket umgedeutet** wird: Der Relay verändert nur
den Zielport. Die Quelladresse bleibt die des iPhones, und der Zeitstempel
entsteht weiterhin auf dem Fernseher. Damit bleibt die Messung in genau der
Clock-Domain, für die PTP gedacht ist.

---

## 3. Baustein 1: nqptp unprivilegiert machen

Zwei Patches, beide in `native/patches/nqptp/`:

### 0004 – unprivilegierte Ports

```c
-  open_sockets_at_port(NULL, 319, &sockets_open_stuff);
-  open_sockets_at_port(NULL, 320, &sockets_open_stuff);
+  open_sockets_at_port(NULL, 1319, &sockets_open_stuff);
+  open_sockets_at_port(NULL, 1320, &sockets_open_stuff);
```

Damit fällt die Capability-Anforderung weg. Der Kontrollport 9000 und das
Shared-Memory-Interface bleiben unverändert – daran hängt `shairport-sync`, und
beide sind unprivilegiert.

**Zweiter Teil desselben Patches:** nqptp prüft bei jedem Paket

```c
if (sender_port == receiver_port) { ... }
```

weil ein echter PTP-Teilnehmer von 319 nach 319 spricht. Ein Relay, der nur den
**Ziel**port umschreibt, lässt den Quellport auf 319 – das Paket würde also
verworfen. Der Patch akzeptiert für die Empfängerports 1319/1320 jeden
Quellport:

```c
if (sender_port == receiver_port || receiver_port == 1319 || receiver_port == 1320) {
```

### 0005 – die Uhr vom Announce lernen

nqptp ordnet Uhren über die **Absenderadresse** zu:

```c
int the_clock = find_clock_source_record(sender_string, clocks_private);
```

Die Adresse stammt aus dem Steuerkanal (Port 9000), über den `shairport-sync`
seine Timing-Peers anmeldet. In unserem Fall entsteht daraus ein Konflikt:

- Die AirPlay-Session läuft über **IPv6 link-local**, also meldet Shairport einen
  IPv6-Peer an.
- Das PTP kommt über **IPv4** (empirisch: die PTP-Pakete erscheinen im
  ARP-Poisoning-Pfad, die IPv6-Strecke bleibt unberührt).
- Die Absenderadresse `192.0.2.10` ist nqptp unbekannt → das Paket wird
  verworfen, obwohl es korrekt ankommt.

Der Patch legt beim ersten `Announce` von einer unbekannten Adresse einen
Uhr-Eintrag an:

```c
if ((the_clock == -1) && ((buf[0] & 0xF) == Announce)) {
    the_clock = create_clock_source_record(sender_string, clocks_private);
}
```

Die Uhr-ID selbst stammt aus dem PTP-Paket, nicht aus der Adresse – Shairport
bekommt also dieselbe `master_clock_id`, die es erwartet.

### Shared Memory auf Android

nqptp übergibt das Ergebnis über POSIX-Shared-Memory; `shairport-sync` liest es
über `NQPTP_SHM_DIRECTORY`. Android hat kein `/dev/shm`, deshalb bringt Patch
0002 einen kleinen Shim mit, der `shm_open`/`shm_unlink` auf
`$NQPTP_SHM_DIRECTORY/<name>` abbildet.

Das Verzeichnis liegt im **internen** App-Verzeichnis. Der ursprüngliche Code
benutzte `/data/media/0/Android/data/...`, was nur funktioniert, solange nqptp
als root läuft: eine App-UID darf dort nicht schreiben.

---

## 4. Baustein 2: die App ohne `su`

`ReceiverService.startRoot()` startete nqptp bisher über eine Root-Shell, weil
eben jene Ports gebunden werden mussten. Jetzt gilt:

```kotlin
val process = try {
    ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
} catch (error: IOException) {
    // Kein Root: nqptp läuft als eigener Benutzer auf 1319/1320.
    ProcessBuilder("/system/bin/sh", "-c", script).redirectErrorStream(true).start()
}
```

Das Skript selbst bleibt fast unverändert. Es

- setzt `NQPTP_SHM_DIRECTORY`,
- startet `libnqptp.so` als Kindprozess,
- wartet, bis die Shared-Memory-Datei existiert (`@nqptp up`),
- hält den Prozess über stdin offen und räumt beim Schließen auf.

Zwei Zeilen darin laufen ohne root ins Leere und stören nicht: `cmd wifi
force-low-latency-mode` (nur mit Root erlaubt) und der `flock` auf einer Datei,
die im App-Verzeichnis liegt.

Zusätzlich wird `AIRPLAY_2_ENABLED` in `app/build.gradle` auf `true` gesetzt –
vorher war AirPlay 2 im Build **abgeschaltet**, unabhängig von `su`.

---

## 5. Baustein 3: der Relay

### 5.1 Warum ein Relay und warum an dieser Stelle

Weil PTP an die Empfängeradresse geht (Sperre 2), muss der Relay zwei Dinge
können:

1. die Adresse `198.51.100.20` im LAN **auf sich ziehen** (ARP),
2. alles, was an diese Adresse geht, **unverändert weiterleiten** – bis auf die
   zwei PTP-Ports.

Ein Router scheidet dafür aus: Bei gleichem Subnetz liegt er nicht im Pfad, und
Multicast – das hier ohnehin nicht verwendet wird – ließe sich nicht per DNAT
umbiegen.

### 5.2 ARP-Spoofing (L2-MITM)

> [!WARNING]
> Dieser Schritt ist ein **ARP-Spoofing**: Der Relay trägt seine eigene MAC in die
> ARP-Tabellen der anderen Geräte ein und gibt sich damit als Empfänger aus.
> Damit wird der Verkehr zum Fernseher über den Relay geleitet. Nur im eigenen
> Netz mit eigenen Geräten vertretbar; beim Beenden werden die Einträge wieder
> korrigiert.

Der Relay schickt allen Nachbarn außer dem Fernseher selbst eine
ARP-Antwort der Form „198.51.100.20 liegt bei meiner MAC". Der Fernseher wird
bewusst **nicht** angesprochen, damit er keinen Adresskonflikt erkennt.

Ab diesem Moment adressiert das iPhone seine Pakete an die MAC des Hosts.

### 5.3 Weiterleitung und Portumschreibung

Der Host hat `net.ipv4.ip_forward=1` und leitet die Pakete im Kernel weiter
(zurück auf dasselbe Interface, „one-armed routing"). Nur die zwei PTP-Ports
werden umgeschrieben:

```
iptables -t nat -A PREROUTING -i eth0 -d 198.51.100.20 \
    -p udp --dport 319 -j DNAT --to-destination 198.51.100.20:1319
iptables -t nat -A PREROUTING -i eth0 -d 198.51.100.20 \
    -p udp --dport 320 -j DNAT --to-destination 198.51.100.20:1320
```

Weil ufw auf dem Host die Forward-Kette auf DROP stehen hat, kommen zwei
ACCEPT-Regeln für genau diese Adresse dazu.

**Wichtig:** DNAT ändert nur den Zielport. Quell-IP und Quellport bleiben, wie
der Sender sie gesetzt hat. Genau das braucht nqptp (Adresszuordnung aus
Patch 0005, Quellport-Freigabe aus Patch 0004).

Der Rest der Session – RTSP, RTP-Audio, Metadaten – wird unverändert
durchgereicht und ist von der Umleitung nicht betroffen.

### 5.4 Warum die Quelladresse bleiben muss

Würde der Relay die Pakete „neu abschicken" (eigene Quell-IP), wäre die Messung
wertlos: PTP misst die Abweichung der eigenen Uhr gegen Pakete, die an der
eigenen Netzwerkkarte ankommen. Jede Indirektion, die die Adresse oder den
Empfangszeitpunkt verändert, zerstört genau die Größe, die gemessen werden soll.

Aus demselben Grund läuft nqptp **auf dem Fernseher** und nicht auf dem Host:
Ein Offset, der auf dem Host gemessen wurde, gilt für die Uhr des Hosts, nicht
für die des Fernsehers. Die Differenz zweier Uhren auf zwei Geräten lässt sich
nicht mit der nötigen Präzision nachträglich bestimmen.

### 5.5 Empfänger- und Sendererkennung

Ein dauerhaftes Poisoning aller Nachbarn wäre invasiv. Empfänger und Sender
werden deshalb getrennt und zu unterschiedlichen Zeitpunkten bestimmt: der
Empfänger **einmal beim Start**, der Sender **fortlaufend**.

#### 5.5.1 Empfänger (einmalig)

Der Relay fragt mDNS nach dem AirPlay-Dienst mit dem konfigurierten Namen:

```python
def resolve_receiver(names):
    out = run("avahi-browse", "-prt", "_airplay._tcp").stdout
    for line in out.splitlines():
        fields = line.split(";")
        if len(fields) < 9 or fields[0] != "=" or fields[2] != "IPv4":
            continue
        if fields[3].replace("\\032", " ") in names:
            return fields[7]
```

`-prt` liefert parsebare, aufgelöste und danach beendete Ausgabe. Das Ergebnis
ist die **IPv4-Adresse** aus der mDNS-Antwort – DNS wird nicht befragt. Leerzeichen
im Dienstnamen kommen escaped als `\032` an, daher die Ersetzung.

`--tv-name` ist **wiederholbar**; der erste Treffer gewinnt. In der Unit stehen
zwei Namen, weil der Instanzname eine *Einstellung* ist und sich zwischen
Versionen ändern kann:

| Name | Herkunft |
|---|---|
| `TV Audio` | Default der App seit 1.9.1 |
| `BRAVIA Audio` | Default bis 1.9.0; bleibt gespeichert, solange die App-Daten nicht geleert werden |

Der Name ist `Prefs.SERVER_NAME`. Ein umbenanntes Projekt, Repository oder
App-Label ändert daran nichts – nur ein geänderter Default oder eine geleerte
App-Datenbank.

Schlägt die Auflösung fehl, bricht der Dienst mit einer klaren Meldung ab
(`mDNS has no _airplay._tcp service called [...]`). `--tv <adresse>` überspringt
die Suche vollständig.

#### 5.5.2 Interface und Host-Adresse

Beides wird abgeleitet, nicht konfiguriert:

```python
iface   = route_iface(tv)    # ip -4 route get 198.51.100.20 → "dev eth0"
host_ip = iface_ipv4(iface)  # ip -4 -o addr show dev eth0 → 203.0.113.5
```

Damit ist das Interface das, über das der Empfänger tatsächlich erreichbar ist –
nicht einfach das erste vorhandene.

#### 5.5.3 MAC des Empfängers

```python
tv_mac = neighbours().get(tv)   # ip -4 neigh show
```

Fehlt der Eintrag, schickt der Relay eine ARP-Anfrage für den Empfänger, wartet
0,5 s und liest erneut. Ohne MAC werden keine Regeln gebaut.

#### 5.5.4 Kandidaten

| Weg | Auslöser | Wie |
|---|---|---|
| passiv | laufend | `learn_from_arp()` liest ARP-**Anfragen** (op=1) auf dem AF_PACKET-Socket. Wer nach der IP des Empfängers fragt (`tpa == tv`), wird Kandidat. |
| aktiv | erste 90 s (`--scan-window`), nur solange kein Sender bestätigt ist | `scan()` schickt ARP-Anfragen an alle Adressen des /24 und übernimmt die Antwortenden aus `ip -4 neigh`. |

Immer ausgeschlossen: die eigene Adresse, der Empfänger selbst, die eigene MAC
und alles aus `--exclude` (in der Unit die Admin-Maschine, damit `adb` direkt
bleibt).

Der aktive Scan ist die Antwort auf ein praktisches Problem: Hat der Sender die
MAC des Fernsehers noch im ARP-Cache, fragt er nicht – der Relay würde ihn
passiv nie bemerken.

#### 5.5.5 Bestätigung

Ein Kandidat wird erst dann dauerhaft übernommen, wenn seine **PTP-Pakete**
tatsächlich beim Relay ankommen:

```python
if int.from_bytes(udp[2:4], "big") in self.ports:
    self.counted += 1
    self.add(source, macs(frame[6:12]), confirmed=True)
```

Das ist die belastbarste Definition von „Sender" und unabhängig davon, über
welchen Stack die AirPlay-Steuerverbindung läuft. Ein früherer Versuch, über TCP
auf Port 7100 zu bestätigen, scheiterte: Die RTSP-Session läuft über **IPv6**
und ist im IPv4-Pfad des Relays gar nicht sichtbar.

#### 5.5.6 Freigabe

Nicht bestätigte Kandidaten werden nach `--candidate-ttl` (8 s) wieder
freigegeben:

```python
self.claim(address, peer["mac"], holder=self.tv_mac)   # korrigierende ARP-Antwort
del self.peers[address]
```

Beim Beenden räumt `down()` auf dieselbe Weise alle Peers ab, entfernt die
iptables-Regeln und stellt `ip_forward` und `rp_filter` zurück.

Bestätigte Peers bleiben bestehen, solange der Dienst läuft – auch über
Pausen der Wiedergabe hinweg.

#### 5.5.7 Grenzen dieser Erkennung

- **Der Empfänger wird nur beim Start aufgelöst.** Wechselt der Fernseher die
  IP, zeigen die Regeln auf die alte Adresse, bis der Dienst neu startet.
- **Ein später startender Sender mit warmer ARP-Tabelle** wird nur erkannt, wenn
  er nach dem Fernseher fragt. Sonst hilft `--peer <ip>[@mac]` oder ein Neustart
  (der das 90-s-Fenster erneut öffnet).

Beides ist bewusst in Kauf genommen: Der Relay läuft als Dienst über Tage, und
ein periodisches Neu-Auflösen würde zusätzliche Komplexität für einen Fall
bedeuten, der im Heimnetz selten eintritt.

`--exclude` hält einzelne Hosts dauerhaft heraus, `--peer ip[@mac]` pinnt einen
Sender fest.

---

## 6. Ablauf einer Session

| # | Ereignis |
|---|---|
| 1 | iPhone sucht per mDNS `_airplay._tcp` → „BRAVIA Audio" → `198.51.100.20:7100` |
| 2 | Relay erfährt den Sender aus dessen ARP-Anfrage für `198.51.100.20` |
| 3 | Relay beantwortet ARP mit seiner MAC und leitet alles Weitere an den Fernseher weiter |
| 4 | iPhone baut RTSP auf – über IPv6 link-local, unberührt vom Relay |
| 5 | Sender beginnt PTP unicast an `198.51.100.20:319/320`; die Pakete landen beim Relay |
| 6 | DNAT schreibt auf 1319/1320 um, Quell-IP und -Port bleiben |
| 7 | nqptp (App-UID) empfängt, lernt die Uhr aus `Announce`/`Sync`/`Follow_Up`, schreibt den Offset in das Shared-Memory-Segment |
| 8 | shairport-sync liest den Offset, rechnet RTP-Timestamps in Abspielzeit um, dekodiert AAC und spielt über AAudio |
| 9 | Relay bestätigt den Sender an den PTP-Paketen und gibt alle anderen Kandidaten frei |

Ab Schritt 9 bleibt genau ein Peer übrig:

```
state: 1 peer(s), 1 confirmed, 2125 ptp frames
```

---

## 7. Zeitliche Genauigkeit

PTP in dieser Form ist eine **Einwegmessung**: nqptp ist passiv, es sendet kein
`Delay_Req` und misst keine Pfadlatenz. Der Offset enthält damit die Laufzeit
Sender→Empfänger als konstanten Fehler.

Beitragende Terme:

| Term | Größenordnung | Wirkung |
|---|---|---|
| Pfad Sender→Relay | < 1 ms | konstant |
| Weiterleitung im Relay | ~0,1–1 ms | konstant plus Jitter |
| Pfad Relay→Fernseher | < 1 ms | konstant |

Der konstante Anteil ist unkritisch: Er verschiebt die Wiedergabe um Bruchteile
einer Millisekunde, bei einem Puffer im Sekundenbereich also irrelevant. Der
Jitter wird vom Clock-Servo in nqptp gefiltert.

Gegenüber dem HomePod bleibt damit ein Versatz in der Größenordnung einer
Millisekunde – deutlich unter der Hörschwelle von etwa 10 ms.

**Was fehlt:** eine frame-genaue Abspielposition. Bei klassischem AirPlay
berechnet Patch 0014 sie aus dem RTP-Frame und dem tatsächlichen
Audio-Ausgabezeitpunkt; für AirPlay 2 gibt es das nicht. Die App schätzt die
Position deshalb aus der zuletzt gemeldeten Sender-Position und der verstrichenen
Zeit. Für Fortschrittsbalken und mitlaufende Lyrics reicht das; für
lippensynchrones Video nicht.

---

## 8. Berechtigungen – wer darf was

| Komponente | Benutzer | Rechte |
|---|---|---|
| nqptp auf dem Fernseher | App-UID (`u0_a155`) | unprivilegiert, Ports 1319/1320 |
| shairport-sync | App-UID | unprivilegiert |
| App | normaler Android-Prozess | kein `su`, keine Capability |
| Relay | root auf dem Host | Raw-ARP, `ip_forward`, `nat`-Tabelle |

Root wird also ausschließlich auf dem **Host** benötigt – einem gewöhnlichen
Linux-Rechner, auf dem das eine Selbstverständlichkeit ist. Der Fernseher bleibt
unangetastet: kein Root, kein entsperrter Bootloader, keine geflashte Firmware.

---

## 9. Diagnose

```bash
# Laufen nqptp und die Engine als App-UID?
adb shell 'ps -A | grep -iE "nqptp|:engine"'

# Sind die unprivilegierten Ports gebunden?  (0x0527=1319, 0x0528=1320)
adb shell 'cat /proc/net/udp | awk "{print \$2}" | grep -E "0527|0528"'

# Welcher Modus läuft?
adb logcat -s Shairport:V | grep -i buffered

# Relay-Zustand
journalctl -u airplay2-ptp-relay -f
```

Typische Befunde:

| Symptom | Ursache |
|---|---|
| `No su; starting classic AirPlay` | alter Build ohne Port-Patch |
| Zähler steigt nicht | Relay nicht im Pfad (ARP) oder Sender nicht bestätigt |
| Zähler steigt, kein Ton | nqptp verwirft (Adresszuordnung) – Patch 0005 fehlt |
| `NQPTP clock is not available` | nqptp läuft nicht oder Shared Memory passt nicht |
| AirPlay 1 statt 2 | `AIRPLAY_2_ENABLED` false oder `AIRPLAY_2`-Pref zurückgesetzt |

---

## 10. Verworfene Wege

| Idee | Warum verworfen |
|---|---|
| Portforwarding am Router | Bei gleichem Subnetz liegt der Router nicht im Pfad; der Empfänger ist direkt adressiert |
| nqptp auf dem Host, Shairport auf dem TV | Getrennte Clock-Domains; der Offset gilt für die falsche Uhr |
| Offset vom Host an den TV schicken | Dasselbe Problem, zusätzlich µs-genaue Synchronisation zweier Hosts nötig |
| Multicast-Mitschnitt | PTP ist hier Unicast; nqptp tritt keiner Gruppe bei |
| IPv6 mit NDP-Poisoning | iOS ignoriert die unsolicited Neighbor Advertisements; die IPv6-Strecke blieb messbar unberührt |
| Kernel-Exploit / temporärer Root | Nicht nötig, riskant, ohne Recovery am Gerät |
| `VpnService` in der App | Eingehender Verkehr an die eigene LAN-Adresse erreicht das TUN nicht |

---

## 11. Grenzen

- **Sender und Empfänger müssen im selben L2-Segment liegen.** mDNS und PTP werden
  nicht geroutet. Ein Sender in einem anderen WLAN oder VLAN erreicht den
  Fernseher nicht sauber: Die TCP-Verbindung kommt zustande, aber es folgt keine
  RTSP-Anfrage und kein PTP – das sieht wie ein Empfängerdefekt aus, ist aber eine
  Netztopologie-Frage.
- **Der Relay ist ein L2-MITM für den Sender.** Fällt der Host aus, erreicht
  dieses Gerät den Fernseher nicht mehr.
- **IPv4 ist Voraussetzung.** PTP muss über IPv4 kommen; das ist bei diesem
  Sender der Fall, ist aber nicht protokollgarantiert.
- **IP-Adressen dürfen sich ändern** – der Empfänger wird per mDNS gefunden,
  der Sender per ARP. Nur `--exclude` und `--peer` enthalten Adressen.
- **nqptp und shairport müssen zusammen aktualisiert werden**; sie teilen ein
  Shared-Memory-Interface mit eigener Versionsnummer.
- **Im Standby ist kein Ton möglich.** Bild-aus (Picture Off) ist der Modus, in
  dem der Ton weiterläuft.

---

## 12. Reproduktion

```bash
# 1. App bauen (Podman auf dem Host, nicht auf dem Mac)
cd ~/build
BRAVIA_KEYSTORE="$PWD/debug.keystore" ./airplay2-relay-release/build.sh out.apk

# 2. Installieren
adb install -r out.apk

# 3. Relay installieren und starten
sudo ~/airplay2-relay/install.sh
```

Der Patch (`bravia-audio.patch`) enthält alle App-Änderungen; die nqptp-Patches
liegen als eigene Dateien unter `native/patches/nqptp/` und werden beim Build in
Dateinamen-Reihenfolge auf den gepinnten Upstream-Commit angewendet.
