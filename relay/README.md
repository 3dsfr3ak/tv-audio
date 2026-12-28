# PTP relay on a routed gateway

This directory covers the **routed** model: the relay is already on the IPv4 path between
sender and receiver, so it only translates the destination port.

For a **flat network**, where the sender reaches the receiver directly, see
[`l2/`](l2/README.md). That variant takes the receiver's address over with **ARP spoofing**
and forwards everything else, so no routing change is needed. It is a layer-2
man-in-the-middle for the sender it detects, and belongs on your own network only.

See the [technical notes in German](DOKUMENTATION.md) for the packet path, receiver clock, and diagnostics.

On devices that keep ports below 1024 from apps, TV Audio's Android NQPTP backend listens on UDP 1319 and 1320; elsewhere it uses 319 and 320 and needs no relay (see [NQPTP port](../README.md#nqptp-port)). An explicitly configured Linux gateway can translate the destination ports for PTP sent over a routed link. Android then measures the clock offset on the television itself.

Use a gateway on the actual IPv4 path between your own sender and Android TV, with the sender and receiver on separate routed networks. IPv4 forwarding and the corresponding firewall permissions are part of the gateway setup. The template handles only port translation for one explicitly configured sender and receiver.

1. Copy [tv-audio-ptp.nft](tv-audio-ptp.nft) to your local firewall configuration directory. Replace the documentation addresses with your own endpoint addresses in the local copy. Keep that copy outside the repository.
2. Check the rules with `nft --check --file <local-file>`. Add the rules through the gateway's normal firewall configuration.
3. Open TV Audio and select it as an AirPlay target. Verify playback and then add the second AirPlay 2 speaker from the sender.

The supplied rules preserve the source address and port so NQPTP can associate the timing packets with the sender. To remove an independently loaded instance of the example table, run `nft delete table ip tv_audio_ptp`.

This routed configuration is a deployment template. End-to-end timing and multiroom playback need verification on the target network.
